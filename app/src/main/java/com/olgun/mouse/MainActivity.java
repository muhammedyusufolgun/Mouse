package com.olgun.mouse;

import android.Manifest;
import android.app.*;
import android.os.*;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.text.Editable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.StyleSpan;
import android.text.TextWatcher;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    private BluetoothAdapter adapter;
    private BluetoothHidDevice hid;
    private BluetoothDevice selected, connected;
    private TextView deviceLabel;
    private Button closeButton, leftButton, rightButton;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private long closeDeadline = 0;
    private int buttons = 0;
    private float lastX,lastY;
    private boolean tracking = false;
    private boolean registered = false;
    private boolean hidConnected = false;
    private String diagnostic = "";
    private boolean shuttingDown = false;
    private int connectAttempts = 0;
    private boolean requestingProxy, visible, discoverRequested;
    private long connectingSince;
    private static final String TAG="MouseHID";
    private long lastRequest;
    private boolean registrationPending;
    private int registrationFailures;
    private long registrationStarted;
    private boolean resetPending;
    private boolean bleMode, bleAdvertising;
    private BluetoothGattServer gatt;
    private BluetoothLeAdvertiser advertiser;
    private BluetoothDevice bleHost;
    private final Set<Integer> subscriptions=new HashSet<>();
    private final Map<Integer,BluetoothGattCharacteristic> bleReports=new HashMap<>();
    private static UUID uuid(int n){return UUID.fromString(String.format(java.util.Locale.US,"%08x-0000-1000-8000-00805f9b34fb",n));}
    private BluetoothGattCharacteristic characteristic(int id,int props,int perms,byte[] value){
        BluetoothGattCharacteristic c=new BluetoothGattCharacteristic(uuid(id),props,perms);c.setValue(value);return c;
    }
    private final AdvertiseCallback advCallback=new AdvertiseCallback(){
        public void onStartSuccess(AdvertiseSettings settings){handler.post(()->{if(!bleMode)return;bleAdvertising=true;diagnostic="BLE HID hazır • Bilgisayardan cihaz ekleyin";updateStatus();});}
        public void onStartFailure(int error){handler.post(()->bleError("BLE yayın hatası "+error));}
    };
    private void bleError(String message){trace(message);stopBle();diagnostic=message;updateStatus();}
    private void stopBle(){bleMode=false;bleAdvertising=false;subscriptions.clear();bleReports.clear();bleHost=null;hidConnected=false;connected=null;try{if(advertiser!=null)advertiser.stopAdvertising(advCallback);if(gatt!=null)gatt.close();}catch(Exception e){trace(e.toString());}gatt=null;}
    private void startBle(){
        if(bleMode)return;
        if(Build.VERSION.SDK_INT>=31 && checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{Manifest.permission.BLUETOOTH_ADVERTISE},46);return;}
        try{
            bleMode=true;registered=false;registrationPending=false;hidConnected=false;connected=null;
            if(hid!=null){hid.unregisterApp();adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE,hid);hid=null;}
            advertiser=adapter.getBluetoothLeAdvertiser();
            if(advertiser==null){bleError("BLE çevre birimi desteği yok");return;}
            gatt=((BluetoothManager)getSystemService(BLUETOOTH_SERVICE)).openGattServer(this,gattCallback);
            if(gatt==null){bleError("BLE GATT sunucusu açılamadı");return;}
            BluetoothGattService service=new BluetoothGattService(uuid(0x1812),BluetoothGattService.SERVICE_TYPE_PRIMARY);
            int read=BluetoothGattCharacteristic.PROPERTY_READ, enc=BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED;
            service.addCharacteristic(characteristic(0x2a4a,read,enc,new byte[]{0x11,1,0,2}));
            service.addCharacteristic(characteristic(0x2a4b,read,enc,combinedDescriptor()));
            service.addCharacteristic(characteristic(0x2a4c,BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED,new byte[]{0}));
            for(int id=1;id<=2;id++){
                BluetoothGattCharacteristic c=characteristic(0x2a4d,read|BluetoothGattCharacteristic.PROPERTY_NOTIFY,enc,new byte[id==1?4:8]);
                BluetoothGattDescriptor ref=new BluetoothGattDescriptor(uuid(0x2908),enc);ref.setValue(new byte[]{(byte)id,1});c.addDescriptor(ref);
                BluetoothGattDescriptor ccc=new BluetoothGattDescriptor(uuid(0x2902),enc|BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED);ccc.setValue(new byte[]{0,0});c.addDescriptor(ccc);
                service.addCharacteristic(c);bleReports.put(id,c);
            }
            diagnostic="BLE HID kaydı hazırlanıyor";updateStatus();
            if(!gatt.addService(service))bleError("Android BLE HID servisini reddetti");
        }catch(Exception e){bleError("BLE HID kullanılamıyor: "+e.getClass().getSimpleName());}
    }
    private final BluetoothGattServerCallback gattCallback=new BluetoothGattServerCallback(){
        public void onServiceAdded(int status,BluetoothGattService service){handler.post(()->{
            if(!bleMode)return;if(status!=BluetoothGatt.GATT_SUCCESS){bleError("BLE HID kayıt hatası "+status);return;}
            try{advertiser.startAdvertising(new AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY).setConnectable(true).build(),new AdvertiseData.Builder().addServiceUuid(new ParcelUuid(uuid(0x1812))).build(),advCallback);}catch(Exception e){bleError("BLE yayın başlatılamadı");}
        });}
        public void onConnectionStateChange(BluetoothDevice d,int status,int state){handler.post(()->{
            if(!bleMode||gatt==null)return;
            if(state==BluetoothProfile.STATE_CONNECTED){if(bleHost!=null&&!bleHost.equals(d)||selected!=null&&!selected.equals(d)){gatt.cancelConnection(d);return;}bleHost=d;subscriptions.clear();}
            else if(bleHost!=null&&bleHost.equals(d)){bleHost=null;subscriptions.clear();hidConnected=false;connected=null;diagnostic="BLE HID yeniden bağlantı bekliyor";updateStatus();}
        });}
        public void onCharacteristicReadRequest(BluetoothDevice d,int request,int offset,BluetoothGattCharacteristic c){handler.post(()->respond(d,request,offset,c.getValue()));}
        public void onDescriptorReadRequest(BluetoothDevice d,int request,int offset,BluetoothGattDescriptor desc){handler.post(()->respond(d,request,offset,desc.getValue()));}
        public void onDescriptorWriteRequest(BluetoothDevice d,int request,BluetoothGattDescriptor desc,boolean prepared,boolean response,int offset,byte[] value){handler.post(()->{
            if(gatt==null)return;
            boolean ok=!prepared&&offset==0&&value.length==2&&desc.getUuid().equals(uuid(0x2902))&&d.equals(bleHost)&&d.getBondState()==BluetoothDevice.BOND_BONDED;
            if(ok){for(int id:bleReports.keySet())if(bleReports.get(id)==desc.getCharacteristic()){if(value[0]==1&&value[1]==0)subscriptions.add(id);else subscriptions.remove(id);}
                desc.setValue(value);
                hidConnected=subscriptions.contains(1)&&subscriptions.contains(2);
                if(hidConnected){selected=d;connected=d;getPreferences(0).edit().putString("device",d.getAddress()).apply();diagnostic="BLE HID bağlı";}updateStatus();}
            if(response)gatt.sendResponse(d,request,ok?0:BluetoothGatt.GATT_FAILURE,0,null);
        });}
        public void onCharacteristicWriteRequest(BluetoothDevice d,int request,BluetoothGattCharacteristic c,boolean prepared,boolean response,int offset,byte[] value){handler.post(()->{if(gatt!=null&&response)gatt.sendResponse(d,request,BluetoothGatt.GATT_FAILURE,0,null);});}
    };
    private void respond(BluetoothDevice d,int request,int offset,byte[] value){if(gatt==null)return;if(value==null||offset<0||offset>value.length)gatt.sendResponse(d,request,BluetoothGatt.GATT_INVALID_OFFSET,offset,null);else gatt.sendResponse(d,request,0,offset,Arrays.copyOfRange(value,offset,value.length));}
    private boolean sendBle(int id,byte[] value){if(gatt==null||bleHost==null||!hidConnected||!subscriptions.contains(id))return false;BluetoothGattCharacteristic c=bleReports.get(id);c.setValue(value);return gatt.notifyCharacteristicChanged(bleHost,c,false);}

    private final StringBuilder hidTrace=new StringBuilder();
    private void trace(String message){String line=SystemClock.elapsedRealtime()+" "+message;android.util.Log.i(TAG,line);if(hidTrace.length()>12000)hidTrace.delete(0,6000);hidTrace.append(line).append('\n');}
    private void showHidDiagnostics(){ActivityManager.RunningAppProcessInfo info=new ActivityManager.RunningAppProcessInfo();ActivityManager.getMyMemoryState(info);String report="Mouse HID diagnostic v4\nAndroid SDK: "+Build.VERSION.SDK_INT+"\nModel: "+Build.MODEL+"\nProcess importance: "+info.importance+"\nHID proxy: "+(hid!=null)+"\nRegistered: "+registered+"\n"+hidTrace;new AlertDialog.Builder(this).setTitle("HID tanılama").setMessage(report).setPositiveButton("Kopyala",(d,w)->((android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("HID diagnostic",report))).setNegativeButton("Kapat",null).show();}
    private final Runnable recovery = new Runnable(){ public void run(){ if(shuttingDown)return; try{ if(visible)maintainBluetooth(); }catch(Exception e){ diagnostic="Bluetooth yeniden hazırlanıyor"; updateStatus(); } handler.postDelayed(this,5000); }};
    @Override protected void onResume(){super.onResume();visible=true;handler.removeCallbacks(recovery);handler.post(recovery);}
    @Override protected void onPause(){visible=false;super.onPause();}
    private int lastHidState = BluetoothProfile.STATE_DISCONNECTED;
    private TouchSurface touchSurface;
    private boolean keyboardMode=false;
    private int modifiers=0;
    private LinearLayout keyboardPanel;
    private LinearLayout mousePanel;
    private LinearLayout connectionRow;
    private TextView footerLabel;
    private View mouseGap;
    private EditText typingField;
    private String lastTyped="";
    private long nextKeyTime=0;
    private int sentKeyCount=0;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private static final byte[] MOUSE_DESCRIPTOR = new byte[] {
        0x05,0x01, 0x09,0x02, (byte)0xA1,0x01, (byte)0x85,0x01, 0x09,0x01, (byte)0xA1,0x00,
        0x05,0x09, 0x19,0x01, 0x29,0x03, 0x15,0x00, 0x25,0x01,
        (byte)0x95,0x03, 0x75,0x01, (byte)0x81,0x02,
        (byte)0x95,0x01, 0x75,0x05, (byte)0x81,0x03,
        0x05,0x01, 0x09,0x30, 0x09,0x31, 0x09,0x38,
        0x15,(byte)0x81, 0x25,0x7F, 0x75,0x08, (byte)0x95,0x03,
        (byte)0x81,0x06, (byte)0xC0, (byte)0xC0
    };
    private static final byte[] KEYBOARD_DESCRIPTOR=new byte[]{
        0x05,0x01,0x09,0x06,(byte)0xA1,0x01,(byte)0x85,0x02,
        0x05,0x07,0x19,(byte)0xE0,0x29,(byte)0xE7,0x15,0x00,0x25,0x01,
        0x75,0x01,(byte)0x95,0x08,(byte)0x81,0x02,
        0x75,0x08,(byte)0x95,0x01,(byte)0x81,0x01,
        0x75,0x08,(byte)0x95,0x06,0x15,0x00,0x25,0x65,
        0x05,0x07,0x19,0x00,0x29,0x65,(byte)0x81,0x00,(byte)0xC0
    };
    private final BluetoothHidDevice.Callback callback = new BluetoothHidDevice.Callback() {
        @Override public void onGetReport(BluetoothDevice device, byte type, byte id, int bufferSize){
            handler.post(()->{if(hid==null)return; if(type==1 && (id==1 || id==2))hid.replyReport(device,type,id,new byte[id==1?4:8]);else hid.reportError(device,(byte)2);});
        }
        @Override public void onSetReport(BluetoothDevice device, byte type, byte id, byte[] data){
            handler.post(()->{if(hid!=null)hid.reportError(device,(byte)(2));});
        }
        @Override public void onAppStatusChanged(BluetoothDevice plugged, boolean registered) {
            runOnUiThread(() -> { if(shuttingDown || bleMode)return; registrationPending=false; trace("onAppStatusChanged registered="+registered); MainActivity.this.registered = registered; if(registered){registrationFailures=0;resetPending=false;} diagnostic = registered ? "HID hazır" : "HID kaydı kapandı"; if(!registered){hidConnected=false;connected=null;} updateStatus(); if (registered && selected != null && hid != null) connectHid(); if(registered && discoverRequested && visible){discoverRequested=false;makeDiscoverable();} });
        }
        @Override public void onConnectionStateChanged(BluetoothDevice device, int state) {
            runOnUiThread(() -> {
                if(bleMode)return;trace("onConnectionStateChanged state="+state);lastHidState=state;
                if (state == BluetoothProfile.STATE_CONNECTED) {if(selected!=null && !selected.equals(device)){if(hid!=null)hid.disconnect(device);return;} if(selected==null){selected=device;getPreferences(0).edit().putString("device",device.getAddress()).apply();} registered=true;registrationPending=false;connected = device;hidConnected = true;diagnostic = "HID bağlı";connectAttempts = 0;}
                else if(state == BluetoothProfile.STATE_CONNECTING){diagnostic="HID bağlanıyor";}
                else if(state == BluetoothProfile.STATE_DISCONNECTING){diagnostic="HID ayrılıyor";}
                else if(state == BluetoothProfile.STATE_DISCONNECTED){if(connected != null && connected.equals(device))connected=null;hidConnected=false;diagnostic="HID bağlantısı kurulamadı";}
                updateStatus();
            });
        }
    };
    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(Color.rgb(245,245,245));
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        adapter = BluetoothAdapter.getDefaultAdapter();
        buildUi();
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, 42);
        else if(adapter!=null && !adapter.isEnabled())startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE),45);
        else startBluetooth();
    }
    private GradientDrawable bg(int color,int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color); d.setCornerRadius(dp(5));
        if(stroke != 0)d.setStroke(dp(2),stroke);
        return d;
    }
    private int dp(int v){return (int)(v*getResources().getDisplayMetrics().density+0.5f);}
    private Button button(String text,int color) {
        Button b=new Button(this);b.setText(text);b.setTextColor(Color.BLACK);b.setAllCaps(false);
        b.setTextSize(13);b.setTypeface(null,Typeface.BOLD);b.setPadding(dp(5),0,dp(5),0);b.setBackground(bg(color,0));return b;
    }
    private CharSequence styledTitle(boolean keyboard){
        String first=keyboard?"Klavye":"Mouse";
        SpannableString s=new SpannableString(first+"/"+(keyboard?"Mouse":"Klavye"));
        s.setSpan(new StyleSpan(Typeface.BOLD),0,first.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return s;
    }
    private void buildUi() {
        LinearLayout root=new LinearLayout(this);root.setOrientation(1);root.setPadding(dp(12),dp(38),dp(12),dp(2));
        root.setBackgroundColor(Color.rgb(245,245,245));setContentView(root);
        TextView title=new TextView(this);title.setText(styledTitle(false));title.setGravity(Gravity.CENTER);
        title.setTextSize(23);title.setTypeface(null,Typeface.NORMAL);title.setTextColor(Color.WHITE);
        title.setBackgroundColor(Color.BLACK);root.addView(title,new LinearLayout.LayoutParams(-1,dp(32)));
        title.setOnClickListener(v->{keyboardMode=!keyboardMode;title.setText(styledTitle(keyboardMode));
            setRequestedOrientation(keyboardMode?ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE:ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            mousePanel.setVisibility(keyboardMode?View.GONE:View.VISIBLE);
            connectionRow.setVisibility(keyboardMode?View.GONE:View.VISIBLE);
            footerLabel.setVisibility(keyboardMode?View.GONE:View.VISIBLE);
            mouseGap.setVisibility(keyboardMode?View.GONE:View.VISIBLE);
            keyboardPanel.setVisibility(keyboardMode?View.VISIBLE:View.GONE);
            if(keyboardMode){typingField.setFocusableInTouchMode(true);typingField.requestFocus();handler.postDelayed(()->{if(keyboardMode){typingField.requestFocus();((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(typingField,InputMethodManager.SHOW_FORCED);}},550);}
            else ((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(typingField.getWindowToken(),0);
        });
        LinearLayout row=new LinearLayout(this);connectionRow=row;row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rp=new LinearLayout.LayoutParams(-1,dp(56));rp.topMargin=dp(4);root.addView(row,rp);
        Button pair=button("Eşleş",0xFFAADCF6);row.addView(pair,new LinearLayout.LayoutParams(dp(85),dp(44)));
        pair.setOnClickListener(v->chooseDevice());
        pair.setOnLongClickListener(v->{showHidDiagnostics();return true;});
        deviceLabel=new TextView(this);deviceLabel.setTextSize(12);deviceLabel.setTextColor(Color.BLACK);deviceLabel.setTypeface(null,Typeface.BOLD);
        deviceLabel.setGravity(Gravity.CENTER_VERTICAL);deviceLabel.setPadding(dp(8),0,dp(4),0);
        row.addView(deviceLabel,new LinearLayout.LayoutParams(0,-1,1));
        closeButton=button("Kapat",0xFFF4AAAA);row.addView(closeButton,new LinearLayout.LayoutParams(dp(83),dp(44)));
        closeButton.setOnClickListener(v->{
            if(SystemClock.uptimeMillis()>closeDeadline){
                closeDeadline=SystemClock.uptimeMillis()+3000;closeButton.setText("Onayla");
                handler.postDelayed(()->{if(SystemClock.uptimeMillis()>=closeDeadline)closeButton.setText("Kapat");},3000);
            } else {
                closeDeadline=0;closeButton.setText("Kapat");
                shuttingDown=true;
        if(bleMode)stopBle();
                if(hid!=null && connected!=null)hid.disconnect(connected);
                connected=null;hidConnected=false;updateStatus();
                finishAndRemoveTask();
            }
        });
        View gap=new View(this);mouseGap=gap;root.addView(gap,new LinearLayout.LayoutParams(1,dp(5)));
        LinearLayout pad=new LinearLayout(this);pad.setOrientation(1);pad.setPadding(dp(10),dp(8),dp(10),dp(10));
        pad.setBackground(bg(Color.WHITE,Color.BLACK));
        LinearLayout.LayoutParams padParams=new LinearLayout.LayoutParams(-1,0,2);root.addView(pad,padParams);
        mousePanel=pad;
        touchSurface=new TouchSurface(this);View touch=touchSurface;pad.addView(touch,new LinearLayout.LayoutParams(-1,0,1));
        touch.setOnTouchListener((v,e)->{
            switch(e.getActionMasked()){
                case MotionEvent.ACTION_DOWN: lastX=e.getX();lastY=e.getY();tracking=true;return true;
                case MotionEvent.ACTION_MOVE:
                    if(tracking){float dx=e.getX()-lastX,dy=e.getY()-lastY;
                        sendMovement(Math.round(dx*1.3f),Math.round(dy*1.3f));
                        touchSurface.move(dx,dy);
                        lastX=e.getX();lastY=e.getY();}
                    return true;
                case MotionEvent.ACTION_UP:case MotionEvent.ACTION_CANCEL:tracking=false;return true;
            }return true;
        });
        LinearLayout clicks=new LinearLayout(this);pad.addView(clicks,new LinearLayout.LayoutParams(-1,dp(48)));
        leftButton=button("Sol Buton",0xFFBBBBBB);rightButton=button("Sağ Buton",0xFFBBBBBB);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-1,1);lp.rightMargin=dp(6);clicks.addView(leftButton,lp);
        LinearLayout.LayoutParams rlp=new LinearLayout.LayoutParams(0,-1,1);rlp.leftMargin=dp(6);clicks.addView(rightButton,rlp);
        bindClick(leftButton,1);bindClick(rightButton,2);
        TextView footer=label("Muhammed Yusuf OLGUN");footerLabel=footer;footer.setTextColor(0xFFAAAAAA);footer.setTextSize(12);
        LinearLayout.LayoutParams fp=new LinearLayout.LayoutParams(-1,dp(18));fp.topMargin=0;root.addView(footer,fp);
        keyboardPanel=new LinearLayout(this);keyboardPanel.setOrientation(1);keyboardPanel.setVisibility(View.GONE);
        root.addView(keyboardPanel,new LinearLayout.LayoutParams(-1,-2));
        buildKeyboard();
        View remainingSpace=new View(this);root.addView(remainingSpace,new LinearLayout.LayoutParams(1,0,1));
        updateStatus();
    }
    private TextView label(String s){TextView t=new TextView(this);t.setText(s);t.setTextSize(13);t.setTextColor(Color.BLACK);t.setTypeface(null,Typeface.BOLD);t.setGravity(Gravity.CENTER);return t;}
    private void bindClick(Button b,int mask){
        b.setOnTouchListener((v,e)->{
            if(e.getActionMasked()==MotionEvent.ACTION_DOWN){buttons|=mask;b.setBackground(bg(0xFFE4E4E4,0));report(0,0,0);return true;}
            if(e.getActionMasked()==MotionEvent.ACTION_UP||e.getActionMasked()==MotionEvent.ACTION_CANCEL){
                buttons &= ~mask;b.setBackground(bg(0xFFBBBBBB,0));report(0,0,0);return true;
            }return true;
        });
    }
    private void sendMovement(int x,int y){
        while(x!=0||y!=0){int dx=Math.max(-127,Math.min(127,x)),dy=Math.max(-127,Math.min(127,y));
            report(dx,dy,0);x-=dx;y-=dy;}
    }
    private void report(int dx,int dy,int wheel){
        if(bleMode){sendBle(1,new byte[]{(byte)buttons,(byte)dx,(byte)dy,(byte)wheel});return;}
        if(hid==null||connected==null||!hidConnected){if(deviceLabel!=null)deviceLabel.setText(registered ? "HID bağlantısı yok: Windows fare olarak bağlanmadı" : "HID kaydı başarısız: cihaz desteğini kontrol edin");return;}
        try{boolean sent=hid.sendReport(connected,1,new byte[]{(byte)buttons,(byte)dx,(byte)dy,(byte)wheel});
            if(!sent)deviceLabel.setText("HID raporu gönderilemedi");}
        catch(SecurityException ex){deviceLabel.setText("Bluetooth izni gerekli");}
    }
    private void updateStatus(){
        if(deviceLabel==null)return;
        if(bleMode){deviceLabel.setText(hidConnected?"BLE HID • Klavye / Mouse bağlı":diagnostic);return;}
        boolean bonded=selected!=null && (Build.VERSION.SDK_INT<31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED) && selected.getBondState()==BluetoothDevice.BOND_BONDED;
        deviceLabel.setText(hidConnected && connected!=null ? "Eşleşme var • Bağlı: "+connected.getName() : bonded ? "Eşleşme var • "+(hid==null?"HID profil servisi bekleniyor":!registered?(diagnostic.isEmpty()?"HID kaydı bekleniyor":diagnostic):diagnostic) : (registered?"HID hazır • Cihaz seçin / eşleştirin":diagnostic.isEmpty()?"HID hazırlanıyor":diagnostic));
    }
    private void connectHid(){
        if(shuttingDown || hid==null || selected==null || !registered || !visible)return;
        if(selected.getBondState()!=BluetoothDevice.BOND_BONDED)return;
        if(connected!=null && !connected.equals(selected)){hid.disconnect(connected);return;}
        int state=hid.getConnectionState(selected);
        if(state==BluetoothProfile.STATE_CONNECTED){connected=selected;hidConnected=true;updateStatus();return;}
        if(state==BluetoothProfile.STATE_DISCONNECTED){hidConnected=false;connected=null;connectingSince=SystemClock.elapsedRealtime();boolean accepted=hid.connect(selected);diagnostic=accepted?"HID bağlanıyor":"HID bağlantı isteği reddedildi";android.util.Log.i(TAG,diagnostic);}
        else if(state==BluetoothProfile.STATE_CONNECTING && connectingSince!=0 && SystemClock.elapsedRealtime()-connectingSince>20000){hid.disconnect(selected);connectingSince=0;diagnostic="HID bağlantısı zaman aşımı";}
        updateStatus();
    }
    private void maintainBluetooth(){
        if(bleMode){if(!adapter.isEnabled())bleError("Bluetooth kapalı");return;}
        if(adapter==null || (Build.VERSION.SDK_INT>=31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED))return;
        if(!adapter.isEnabled()){registrationFailures=0;registrationPending=false;registered=false;hidConnected=false;connected=null;if(hid!=null){adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE,hid);hid=null;}requestingProxy=false;updateStatus();return;}
        if(hid==null){if(!requestingProxy || SystemClock.elapsedRealtime()-lastRequest>15000)startBluetooth();return;}
        if(!registered){registerHid();return;}
        if(selected==null || selected.getBondState()!=BluetoothDevice.BOND_BONDED){Set<BluetoothDevice> hosts=adapter.getBondedDevices();if(hosts.size()==1){BluetoothDevice candidate=hosts.iterator().next();BluetoothClass cls=candidate.getBluetoothClass();if(cls!=null && cls.getMajorDeviceClass()==BluetoothClass.Device.Major.COMPUTER){selected=candidate;getPreferences(0).edit().putString("device",candidate.getAddress()).apply();}}}
        connectHid();
    }
    private void registerHid(){
        if(hid==null || registered || !visible || resetPending)return;
        long now=SystemClock.elapsedRealtime();
        if(registrationPending){
            if(now-registrationStarted>20000){startBle();return;}
            if(selected!=null && selected.getBondState()==BluetoothDevice.BOND_BONDED){
                int state=hid.getConnectionState(selected);
                if(state==BluetoothProfile.STATE_CONNECTED){registered=true;registrationPending=false;connected=selected;hidConnected=true;trace("Confirmed HID connected without registration callback");updateStatus();return;}
                if(state==BluetoothProfile.STATE_DISCONNECTED && now-lastRequest>=10000){lastRequest=now;trace("Pending registration: connect returned "+hid.connect(selected));}
            }
            return;
        }
        if(now-lastRequest<5000)return;
        lastRequest=now;
        if(registrationFailures>=6){diagnostic="HID kayıt reddi • Eşleş'e uzun basın";updateStatus();return;}
        if(registrationFailures>0 && registrationFailures%3==0){
            registrationFailures++;
            resetPending=true;
            BluetoothHidDevice old=hid;
            try{trace("unregisterApp returned "+old.unregisterApp());}catch(Exception e){trace("unregisterApp exception "+e.getClass().getSimpleName());}
            handler.postDelayed(()->{resetPending=false;if(shuttingDown)return;if(hid==old && !registered){adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE,old);hid=null;requestingProxy=false;startBluetooth();}},2000);
            return;
        }
        BluetoothHidDeviceAppSdpSettings sdp=new BluetoothHidDeviceAppSdpSettings("Mouse","Bluetooth Mouse and Keyboard","Olgun",BluetoothHidDevice.SUBCLASS1_COMBO,combinedDescriptor());
        registrationStarted=now;
        ActivityManager.RunningAppProcessInfo info=new ActivityManager.RunningAppProcessInfo();ActivityManager.getMyMemoryState(info);
        if(info.importance>ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND){trace("Registration deferred; importance="+info.importance);diagnostic="Uygulama ön planı bekleniyor";updateStatus();return;}
        boolean accepted=hid.registerApp(sdp,null,null,executor,callback);
        trace("registerApp returned "+accepted+"; importance="+info.importance);
        registrationPending=accepted;
        if(!accepted)registrationFailures++;
        diagnostic=accepted?"HID kayıt yanıtı bekleniyor":"HID kayıt reddi ("+registrationFailures+")";android.util.Log.i(TAG,diagnostic);updateStatus();
    }
    private byte[] combinedDescriptor(){
        byte[] combined=Arrays.copyOf(MOUSE_DESCRIPTOR,MOUSE_DESCRIPTOR.length+KEYBOARD_DESCRIPTOR.length);
        System.arraycopy(KEYBOARD_DESCRIPTOR,0,combined,MOUSE_DESCRIPTOR.length,KEYBOARD_DESCRIPTOR.length);
        return combined;
    }
    private void sendKeyboardReport(int modifier,int code){
        if(bleMode){sendBle(2,new byte[]{(byte)modifier,0,(byte)code,0,0,0,0,0});return;}
        if(!hidConnected||connected==null||hid==null)return;
        try{boolean ok=hid.sendReport(connected,2,new byte[]{(byte)modifier,0,(byte)code,0,0,0,0,0});if(!ok)deviceLabel.setText("HID klavye raporu reddedildi (ID 2)");else if(code!=0){sentKeyCount++;}}
        catch(Exception e){deviceLabel.setText("Klavye raporu gönderilemedi");}
    }
    private void queueKey(int modifier,int code){
        long now=SystemClock.uptimeMillis();
        nextKeyTime=Math.max(nextKeyTime,now)+20;
        handler.postAtTime(()->sendKeyboardReport(modifier,code),nextKeyTime);
        handler.postAtTime(()->sendKeyboardReport(0,0),nextKeyTime+55);
        nextKeyTime+=65;
    }
    // Turkish Q physical key positions; Windows input language must be Turkish Q.
    private int turkishQCode(char ch){
        switch(ch){
            case 'ı': case 'I': return 12;
            case 'i': case 'İ': return 52;
            case 'ğ': case 'Ğ': return 47;
            case 'ü': case 'Ü': return 48;
            case 'ş': case 'Ş': return 51;
            case 'ö': case 'Ö': return 54;
            case 'ç': case 'Ç': return 55;
            default: return keyCode(String.valueOf(ch));
        }
    }
    private void sendTypedText(String text){
        if(!hidConnected || connected==null){deviceLabel.setText("HID bağlı değil: Windows yazı alamıyor");return;}
        for(int i=0;i<text.length();i++){
            char ch=text.charAt(i);
            int code=turkishQCode(ch);
            int mod=Character.isUpperCase(ch)?2:0;
            String shifted="!@#$%^&*()";
            int idx=shifted.indexOf(ch);
            if(idx>=0){code=idx==9?39:30+idx;mod=2;}
            if(ch==32){code=44;mod=0;}
            if(code==0){deviceLabel.setText("Desteklenmeyen karakter: "+ch);continue;}
            queueKey(mod,code);
        }
    }
    private void buildKeyboard(){
        typingField=new EditText(this);
        typingField.setSingleLine(true);
        typingField.setSelectAllOnFocus(false);
        typingField.setHint("Buraya dokunun, Samsung klavyesiyle yazın");
        typingField.setTextSize(15);
        typingField.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        keyboardPanel.addView(typingField,new LinearLayout.LayoutParams(-1,dp(44)));
        typingField.setBackground(bg(Color.WHITE,Color.BLACK));
        typingField.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        typingField.setShowSoftInputOnFocus(true);
        typingField.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(Editable e){
                String current=e.toString();
                int prefix=0;
                while(prefix<lastTyped.length()&&prefix<current.length()&&lastTyped.charAt(prefix)==current.charAt(prefix))prefix++;
                int removed=lastTyped.length()-prefix;
                if(hidConnected)for(int i=0;i<removed;i++)queueKey(0,42);
                if(current.length()>prefix)sendTypedText(current.substring(prefix));
                lastTyped=current;
            }
        });

        /* Physical key grid disabled: use the selected Android/Samsung IME only. */
        /* String[][] rows={
            {"Esc","F1","F2","F3","F4","F5","F6","F7","F8","F9","F10","F11","F12","Del"},
            {"1","2","3","4","5","6","7","8","9","0","-","=","Back"},
            {"Tab","Q","W","E","R","T","Y","U","I","O","P","[","]","Enter"},
            {"Caps","A","S","D","F","G","H","J","K","L",";","'","\\","↑"},
            {"Shift","Z","X","C","V","B","N","M",",",".","/","←","↓","→"},
            {"Ctrl","Alt","Win","Space","AltGr","Home","End","PgUp","PgDn","Ins"}
        };
        for(String[] keys:rows){
            LinearLayout row=new LinearLayout(this);row.setOrientation(0);
            keyboardPanel.addView(row,new LinearLayout.LayoutParams(-1,0,1));
            for(String key:keys){
                Button b=button(key,0xFFE1E1E1);b.setTextSize(11);
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-1,key.equals("Space")?5: key.equals("Enter")||key.equals("Shift")?2:1);
                lp.setMargins(dp(1),dp(1),dp(1),dp(1));row.addView(b,lp);
                b.setOnClickListener(v->keyPress(key,b));
            }
        }
        */
    }
    private void keyPress(String key,Button button){
        int modifier=key.equals("Ctrl")?1:key.equals("Shift")?2:key.equals("Alt")?4:key.equals("Win")?8:key.equals("AltGr")?64:0;
        if(modifier!=0){modifiers^=modifier;button.setBackground(bg((modifiers&modifier)!=0?0xFF92C8F0:0xFFE1E1E1,0));return;}
        int code=keyCode(key);
        if(code==0)return;
        if(hid==null||connected==null||!hidConnected){deviceLabel.setText("HID klavye bağlı değil");return;}
        try{
            byte[] press=new byte[]{(byte)modifiers,0,(byte)code,0,0,0,0,0};
            hid.sendReport(connected,2,press);
            handler.postDelayed(()->{
                if(hid!=null&&connected!=null&&hidConnected){
                    try{hid.sendReport(connected,2,new byte[8]);}catch(Exception ignored){}
                }
            },65);
        }catch(Exception e){deviceLabel.setText("Klavye HID raporu başarısız");}
    }
    private int keyCode(String key){
        if(key.length()==1){
            char ch=Character.toUpperCase(key.charAt(0));
            if(ch>='A'&&ch<='Z')return 4+ch-'A';
            if(ch>='1'&&ch<='9')return 30+ch-'1';
            if(ch=='0')return 39;
            switch(ch){case '-':return 45;case '=':return 46;case '[':return 47;case ']':return 48;case '\\':return 49;case ';':return 51;case '\'':return 52;case ',':return 54;case '.':return 55;case '/':return 56;}
        }
        if(key.startsWith("F")){try{int n=Integer.parseInt(key.substring(1));if(n>=1&&n<=12)return 57+n;}catch(Exception ignored){}}
        switch(key){
            case "Enter":return 40;case "Esc":return 41;case "Back":return 42;case "Tab":return 43;
            case "Space":return 44;case "Caps":return 57;case "Ins":return 73;case "Home":return 74;
            case "PgUp":return 75;case "Del":return 76;case "End":return 77;case "PgDn":return 78;
            case "→":return 79;case "←":return 80;case "↓":return 81;case "↑":return 82;
        }
        return 0;
    }
    private void startBluetooth(){
        if(adapter==null || shuttingDown || bleMode)return;
        if(Build.VERSION.SDK_INT>=31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED)return;
        if(!adapter.isEnabled())return;
        String addr=getPreferences(0).getString("device",null);
        if(addr!=null && selected==null){try{selected=adapter.getRemoteDevice(addr);}catch(IllegalArgumentException ignored){}}
        if(hid!=null || (requestingProxy && SystemClock.elapsedRealtime()-lastRequest<15000))return;
        lastRequest=SystemClock.elapsedRealtime();
        requestingProxy=adapter.getProfileProxy(this,new BluetoothProfile.ServiceListener(){
            @Override public void onServiceConnected(int profile,BluetoothProfile proxy){
                requestingProxy=false;
                if(shuttingDown || bleMode || hid!=null){adapter.closeProfileProxy(profile,proxy);return;}
                trace("HID profile proxy connected");hid=(BluetoothHidDevice)proxy;registered=false;registrationPending=false;lastRequest=-5000;registerHid();updateStatus();
            }
            @Override public void onServiceDisconnected(int profile){requestingProxy=false;hid=null;connected=null;hidConnected=false;registered=false;registrationPending=false;updateStatus();}
        },BluetoothProfile.HID_DEVICE);
    }
    private void makeDiscoverable(){
        if(Build.VERSION.SDK_INT>=31 && checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{Manifest.permission.BLUETOOTH_ADVERTISE},43);return;}
        if(!registered){discoverRequested=true;startBluetooth();return;}
        Intent intent=new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
        intent.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION,300);
        startActivityForResult(intent,44);
    }
    private void chooseDevice(){
        if(adapter==null)return;
        registrationFailures=0;
        if(Build.VERSION.SDK_INT>=31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT},42);return;
        }
        if(!adapter.isEnabled()){startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE));return;}
        Set<BluetoothDevice> bonded=adapter.getBondedDevices();
        ArrayList<BluetoothDevice> list=new ArrayList<>(bonded);
        if(list.isEmpty()){
            new AlertDialog.Builder(this).setMessage("Telefonu görünür yapın ve bilgisayardan Bluetooth cihazı ekleyin. HID hazır olmadan eşleştirme yapmayın.")
                .setPositiveButton("Görünür yap",(d,w)->makeDiscoverable())
                .setNegativeButton("İptal",null).show();return;
        }
        String[] names=new String[list.size()];
        for(int i=0;i<list.size();i++)names[i]=(list.get(i).getName()==null?"Cihaz":list.get(i).getName())+" ("+list.get(i).getAddress()+")";
        new AlertDialog.Builder(this).setTitle("Eşleşmiş cihaz seç").setItems(names,(d,which)->{
            selected=list.get(which);getPreferences(0).edit().putString("device",selected.getAddress()).apply();
            connectAttempts=0;updateStatus();if(hid!=null && registered)connectHid();
        }).setNeutralButton("Yeni cihaz / görünür yap",(d,w)->makeDiscoverable())
          .setNegativeButton("İptal",null).show();
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){
        super.onRequestPermissionsResult(request,permissions,results);
        if(request==42&&results.length>0&&results[0]==PackageManager.PERMISSION_GRANTED)startBluetooth();
        if(request==46&&results.length>0&&results[0]==PackageManager.PERMISSION_GRANTED)startBle();
        if(request==43&&results.length>0&&results[0]==PackageManager.PERMISSION_GRANTED)makeDiscoverable();
    }
    private static class TouchSurface extends View {
        private final Paint paint=new Paint(3);
        private float cursorX=-1,cursorY=-1;
        TouchSurface(Context context){super(context);}
        void move(float dx,float dy){
            if(cursorX<0){cursorX=getWidth()/2f;cursorY=getHeight()/2f;}
            cursorX=Math.max(8,Math.min(getWidth()-8,cursorX+dx));
            cursorY=Math.max(8,Math.min(getHeight()-8,cursorY+dy));invalidate();
        }
        @Override protected void onDraw(Canvas canvas){
            super.onDraw(canvas);
            if(cursorX<0){cursorX=getWidth()/2f;cursorY=getHeight()/2f;}
            paint.setColor(Color.BLACK);
            canvas.drawCircle(cursorX,cursorY,dpLocal(6),paint);
            paint.setColor(Color.WHITE);
            canvas.drawCircle(cursorX,cursorY,dpLocal(3),paint);
        }
        private float dpLocal(int n){return n*getResources().getDisplayMetrics().density;}
    }
    @Override protected void onDestroy(){
        shuttingDown=true;
        handler.removeCallbacksAndMessages(null);
        if(hid!=null){try{hid.unregisterApp();if(adapter!=null)adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE,hid);}catch(Exception ignored){}}
        executor.shutdown();
        super.onDestroy();
    }
}
