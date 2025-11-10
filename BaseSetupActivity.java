package com.google.glass.setup;

import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.Intent;
import android.net.NetworkInfo;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.ViewGroup;
import com.google.common.annotations.VisibleForTesting;
import com.google.glass.android.net.ConnectivityManager;
import com.google.glass.android.net.ConnectivityManagerProvider;
import com.google.glass.android.os.PowerManagerProvider;
import com.google.glass.app.GlassActivity;
import com.google.glass.async.AsyncThreadExecutorManager;
import com.google.glass.async.MainThreadExecutorManager;
import com.google.glass.auth.AuthUtils;
import com.google.glass.auth.AuthUtilsProvider;
import com.google.glass.bluetooth.BluetoothDeviceWrapper;
import com.google.glass.bluetooth.BluetoothPairingPolicy;
import com.google.glass.companion.CompanionConstants;
import com.google.glass.companion.CompanionMessagingUtil;
import com.google.glass.companion.Proto;
import com.google.glass.companion.RemoteCompanionProxy;
import com.google.glass.connectivity.InetConnectionState;
import com.google.glass.context.BroadcastReceiverRegistrar;
import com.google.glass.context.BroadcastReceiverRegistrarProvider;
import com.google.glass.logging.FormattingLogger;
import com.google.glass.logging.FormattingLoggers;
import com.google.glass.logging.Log;
import com.google.glass.predicates.Assert;
import com.google.glass.setup.SetupFlowController;
import com.google.glass.sound.SoundManager;
import com.google.glass.time.Stopwatch;
import com.google.glass.userevent.UserEventAction;
import com.google.glass.userevent.UserEventHelper;
import com.google.glass.util.BluetoothHelper;
import com.google.glass.util.SafeBroadcastReceiver;
import com.google.glass.util.SetupHelper;
import com.google.glass.util.WifiHelper;
import com.google.glass.widget.MessageDialog;
import com.google.glass.wifi.WifiScanner;
import java.lang.reflect.InvocationTargetException;
import java.util.List;

/* loaded from: classes.dex */
public abstract class BaseSetupActivity extends GlassActivity implements InetConnectionState.Listener {
    private static final long MIN_SETUP_ACCOUNT_FAILED_DIALOG_MS = 2000;
    private static final FormattingLogger logger = FormattingLoggers.getContextLogger();
    private Stopwatch afterBarcodeTimer;
    protected final BluetoothBondStateBroadcastReceiver bluetoothBondStateListener;
    private BroadcastReceiverRegistrar broadcastReceiverRegistrar;
    protected ConnectivityManager connectivityManager;
    protected final ConnectivityBroadcastReceiver connectivityReceiver;
    protected final GlassSetupRequestBroadcastReceiver glassSetupRequestReceiver;
    protected Handler handler;
    private InetConnectionState inetState;
    private boolean isNetworkConnected;
    protected SetupFlowController setupFlowController;
    protected String setupMethodToLog;
    protected boolean setupStarted;
    private String setupStringFromCompanion;
    private Stopwatch setupTimer;
    protected WifiHelper wifiHelper;
    private WifiScanner wifiScanner;
    protected final UserEventHelper userEventHelper = new UserEventHelper(this);
    private final SetupCompleteBroadcastReceiver setupCompleteReceiver = new SetupCompleteBroadcastReceiver();
    protected final BluetoothHelper bluetoothHelper = new BluetoothHelper();
    protected boolean isLastScan = false;
    LoginFieldsHelper barcodeLoginFields = null;

    protected abstract void handleSetup(String str, String str2, String str3, String str4, boolean z);

    protected abstract void onLoginSucceeded(String str);

    public BaseSetupActivity() {
        this.bluetoothBondStateListener = new BluetoothBondStateBroadcastReceiver();
        this.connectivityReceiver = new ConnectivityBroadcastReceiver();
        this.glassSetupRequestReceiver = new GlassSetupRequestBroadcastReceiver();
    }

    protected enum ErrorCode {
        WIFI_ERROR(R.string.error_message_fail_to_connect_to_network, "w"),
        SETUP_STRING_INCOMPLETE(R.string.sign_in_failed, "s"),
        SETUP_FATAL_ERROR(R.string.sign_in_failed, "a"),
        SETUP_SIGN_IN_ERROR(R.string.sign_in_failed, "c"),
        NETWORK_ERROR(R.string.error_message_fail_to_connect_to_network, "n"),
        UPDATE_CREDENTIAL_ERROR(R.string.update_credential_failed, "r"),
        SCAN_QR_CODE_ERROR(R.string.error_message_qr_code_error, UserEventAction.SETUP_ERROR_CODE_SCAN_QR_CODE_ERROR);

        final String errorLogCode;
        final int errorTitleId;

        ErrorCode(int errorTitleId, String errorLogCode) {
            this.errorTitleId = errorTitleId;
            this.errorLogCode = errorLogCode;
        }
    }

    @Override // com.google.glass.app.GlassActivity, com.google.glass.app.InputDetectingActivity, com.google.glass.app.TimedActivity
    protected void onCreateInternal(Bundle savedInstanceState) {
        super.onCreateInternal(savedInstanceState);
        this.broadcastReceiverRegistrar = BroadcastReceiverRegistrarProvider.getInstance().from(this);
        this.isNetworkConnected = false;
        this.inetState = new InetConnectionState(this);
        this.inetState.addListener(this);
        this.handler = new Handler();
        this.wifiHelper = new WifiHelper(this);
        this.wifiScanner = new WifiScanner(this.wifiHelper, this.userEventHelper, new WifiScanner.WifiCumulativeScannerCallback() { // from class: com.google.glass.setup.BaseSetupActivity.1
            @Override // com.google.glass.wifi.WifiScanner.WifiCumulativeScannerCallback
            public void onCumulativeScanResultsAvailable(boolean isLastScan) {
                BaseSetupActivity.this.isLastScan = isLastScan;
                BaseSetupActivity.this.connectToWifiAfterEncryptionKnown();
            }
        });
        this.connectivityManager = ConnectivityManagerProvider.getInstance().from(this);
        this.setupCompleteReceiver.register(this.broadcastReceiverRegistrar);
        this.afterBarcodeTimer = new Stopwatch("Wifi connect time").start();
    }

    @Override // com.google.glass.app.GlassActivity, com.google.glass.app.TimedActivity
    protected void onDestroyInternal() {
        super.onDestroyInternal();
        if (this.wifiHelper != null) {
            this.wifiHelper.release();
        }
        this.glassSetupRequestReceiver.unregister(this);
        this.bluetoothBondStateListener.unregister(this);
        this.connectivityReceiver.unregister(this);
        this.setupCompleteReceiver.unregister(this.broadcastReceiverRegistrar);
        this.inetState.removeListener(this);
    }

    @Override // com.google.glass.app.GlassActivity, com.google.glass.app.TimedActivity
    protected void onResumeInternal() {
        super.onResumeInternal();
        if (this.setupFlowController != null) {
            this.setupFlowController.startVideoInCurrentCard();
        } else {
            this.setupFlowController = new SetupFlowController(new SetupFlowCallback(), this.userEventHelper);
        }
    }

    @Override // android.app.Activity
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        switch (resultCode) {
            case -1:
                handleSetupViaBarcode(data.getExtras());
                break;
            case 0:
                this.wifiScanner.stopScanning();
                SetupApplication.from(this).onUserActionEnd();
                if (data != null) {
                    String errorMessage = data.getStringExtra(BarcodeScanActivity.EXTRA_ERROR);
                    if (data.hasExtra(BarcodeScanActivity.EXTRA_ERROR_SECONDARY)) {
                        String secondaryMessage = data.getStringExtra(BarcodeScanActivity.EXTRA_ERROR_SECONDARY);
                        handleSetupError(ErrorCode.SCAN_QR_CODE_ERROR, errorMessage, secondaryMessage);
                        break;
                    } else {
                        handleSetupError(ErrorCode.SCAN_QR_CODE_ERROR, errorMessage, null);
                        break;
                    }
                }
                break;
        }
    }

    protected void handleSetupError(ErrorCode errorCode) {
        handleSetupError(errorCode, getResources().getString(errorCode.errorTitleId), null);
    }

    protected void handleSetupError(ErrorCode errorCode, int errorTipsId) {
        handleSetupError(errorCode, getResources().getString(errorCode.errorTitleId), getResources().getString(errorTipsId));
    }

    protected void handleSetupError(ErrorCode errorCode, String errorTitle, String errorTips) {
        this.barcodeLoginFields = null;
        this.isLastScan = false;
        RemoteCompanionProxy proxy = SetupApplication.from(this).getRemoteCompanionProxy();
        if (proxy.isConnected()) {
            Proto.GlassSetupResponse response = new Proto.GlassSetupResponse();
            response.setSetupStatus(2);
            Proto.Envelope envelope = CompanionMessagingUtil.newEnvelope();
            envelope.setGlassSetupResponseG2C(response);
            proxy.sendCompanionMessage(envelope);
        }
        this.userEventHelper.log(UserEventAction.OOBE_SETUP_ERROR, UserEventHelper.createEventTuple("e", errorCode.errorLogCode, "m", this.setupMethodToLog));
        switch (errorCode) {
            case SETUP_FATAL_ERROR:
                handleSetupAccountError();
                break;
            default:
                showErrorDialog(errorTitle, errorTips);
                break;
        }
    }

    /* renamed from: com.google.glass.setup.BaseSetupActivity$2, reason: invalid class name */
    class AnonymousClass2 implements Runnable {
        AnonymousClass2() {
        }

        @Override // java.lang.Runnable
        public void run() {
            BaseSetupActivity.this.showMessage(new MessageDialog.Builder(BaseSetupActivity.this, BaseSetupActivity.this.getSoundManager()).setMessage(R.string.sign_in_failed).setSecondaryMessage(R.string.sign_in_failed_rebooting_tips).setIcon(R.drawable.ic_warning_150).setSound(SoundManager.SoundId.ERROR).setAutoHide(false).setKeepScreenOn(true).setExpanded(true).setHandleConfirm(false).setDismissable(false).setShowProgress(true).build());
            BaseSetupActivity.this.getContentView().setVisibility(8);
            BaseSetupActivity.this.userEventHelper.log(UserEventAction.SETUP_ACCOUNT_FAILED);
            WifiManager wifiManager = (WifiManager) BaseSetupActivity.this.getSystemService("wifi");
            WifiInfo wifiInfo = wifiManager.getConnectionInfo();
            if (wifiInfo == null) {
                BaseSetupActivity.logger.d("No network info to clear.", new Object[0]);
            } else {
                int currentId = wifiInfo.getNetworkId();
                wifiManager.removeNetwork(currentId);
                wifiManager.saveConfiguration();
                BaseSetupActivity.logger.d("Forgot network %s", Integer.valueOf(currentId));
            }
            final long dialogStartTimeMs = System.currentTimeMillis();
            AuthUtilsProvider.getInstance().get(BaseSetupActivity.this).deleteAllAccounts(new Runnable() { // from class: com.google.glass.setup.BaseSetupActivity.2.1
                @Override // java.lang.Runnable
                public void run() {
                    long delayMs = Math.max(BaseSetupActivity.MIN_SETUP_ACCOUNT_FAILED_DIALOG_MS - (System.currentTimeMillis() - dialogStartTimeMs), 0L);
                    BaseSetupActivity.this.handler.postDelayed(new Runnable() { // from class: com.google.glass.setup.BaseSetupActivity.2.1.1
                        @Override // java.lang.Runnable
                        public void run() {
                            PowerManagerProvider.getInstance().from(BaseSetupActivity.this).reboot("handleSetupAccountError");
                        }
                    }, delayMs);
                }
            });
        }
    }

    private void handleSetupAccountError() {
        MainThreadExecutorManager.getMainThreadExecutor().execute(new AnonymousClass2());
    }

    private void showErrorDialog(final String errorTitle, final String errorTips) {
        MainThreadExecutorManager.getMainThreadExecutor().execute(new Runnable() { // from class: com.google.glass.setup.BaseSetupActivity.3
            @Override // java.lang.Runnable
            public void run() {
                BaseSetupActivity.this.showMessage(new MessageDialog.Builder(BaseSetupActivity.this, BaseSetupActivity.this.getSoundManager()).setMessage(errorTitle).setSecondaryMessage(errorTips).setIcon(R.drawable.ic_warning_150).setSound(SoundManager.SoundId.ERROR).setAutoHide(false).setKeepScreenOn(true).setExpanded(true).setHandleConfirm(true).setListener(new MessageDialog.SimpleListener() { // from class: com.google.glass.setup.BaseSetupActivity.3.1
                    @Override // com.google.glass.widget.MessageDialog.SimpleListener, com.google.glass.widget.MessageDialog.Listener
                    public void onDone() {
                        if (!BaseSetupActivity.this.isMessageShowing()) {
                            BaseSetupActivity.this.getContentView().setVisibility(0);
                        }
                        if (BaseSetupActivity.this.setupFlowController != null) {
                            BaseSetupActivity.this.setupFlowController.switchToState(SetupFlowController.State.CHOOSE_PHONE, SetupFlowController.Transition.POP_TO_CHOOSE_PHONE);
                        }
                    }

                    @Override // com.google.glass.widget.MessageDialog.SimpleListener, com.google.glass.widget.MessageDialog.Listener
                    public boolean onConfirmed() {
                        BaseSetupActivity.this.getSoundManager().playSound(SoundManager.SoundId.TAP);
                        onDone();
                        return true;
                    }
                }).build());
                BaseSetupActivity.this.getContentView().setVisibility(8);
            }
        });
    }

    protected void startBarcodeScanner() {
        SetupApplication.from(this).onUserActionStart();
        Intent barcodeScanIntent = new Intent(this, (Class<?>) BarcodeScanActivity.class);
        startActivityForResult(barcodeScanIntent, 0);
    }

    protected void startWifiScanner() throws IllegalAccessException, IllegalArgumentException, InvocationTargetException {
        this.setupTimer = new Stopwatch("Setup time").start();
        this.wifiScanner.startScan(false);
    }

    protected void stopWifiScanner() {
        this.wifiScanner.stopScanning();
    }

    private void connectToWifi(final LoginFieldsHelper loginFields) {
        logger.d("Attempting to connect to Wifi %s %s", this.setupTimer, this.afterBarcodeTimer);
        this.wifiHelper.connect(loginFields.ssid, loginFields.encryption, loginFields.psk, new WifiHelper.WifiConnectionCallback() { // from class: com.google.glass.setup.BaseSetupActivity.4
            @Override // com.google.glass.util.WifiHelper.WifiConnectionCallback
            public void onConnectionFailed() {
                if (BaseSetupActivity.this.barcodeLoginFields != null) {
                    BaseSetupActivity.this.userEventHelper.log(UserEventAction.CONNECTIVITY_WIFI_ASSOCIATE, UserEventHelper.createEventTuple("s", false, "l", Long.valueOf(BaseSetupActivity.this.afterBarcodeTimer.getTotalElapsedMilliseconds()), "e", loginFields.encryption));
                    BaseSetupActivity.logger.d("Could not connect to Wifi %s %s", BaseSetupActivity.this.setupTimer, BaseSetupActivity.this.afterBarcodeTimer);
                    BaseSetupActivity.this.handleSetupError(ErrorCode.WIFI_ERROR, BaseSetupActivity.this.getResources().getString(ErrorCode.WIFI_ERROR.errorTitleId), BaseSetupActivity.this.getResources().getString(R.string.error_message_check_wifi, loginFields.ssid));
                }
            }

            @Override // com.google.glass.util.WifiHelper.WifiConnectionCallback
            public void onConnected() {
                BaseSetupActivity.this.userEventHelper.log(UserEventAction.CONNECTIVITY_WIFI_ASSOCIATE, UserEventHelper.createEventTuple("s", true, "l", Long.valueOf(BaseSetupActivity.this.afterBarcodeTimer.getTotalElapsedMilliseconds()), "e", loginFields.encryption));
                BaseSetupActivity.logger.d("Connected to Wifi %s %s. Checking clock ...", BaseSetupActivity.this.setupTimer, BaseSetupActivity.this.afterBarcodeTimer);
                BaseSetupActivity.this.handleSetup(loginFields.username, loginFields.password, loginFields.token, loginFields.btDeviceForPair, false);
            }
        });
    }

    @Override // com.google.glass.app.GlassActivity
    protected int provideContentView() {
        return R.layout.setup_activity_v2;
    }

    private void handleSetupViaBarcode(Bundle bundle) {
        this.afterBarcodeTimer.reset();
        showMessage(new MessageDialog.Builder(this, getSoundManager()).setMessage(R.string.signing_in).setIcon(R.drawable.ic_person_50).setAutoHide(false).setShowProgress(true).setKeepScreenOn(true).setDismissable(false).setListener(new MessageDialog.SimpleListener() { // from class: com.google.glass.setup.BaseSetupActivity.5
            @Override // com.google.glass.widget.MessageDialog.SimpleListener, com.google.glass.widget.MessageDialog.Listener
            public void onDone() {
                if (!BaseSetupActivity.this.isMessageShowing()) {
                    BaseSetupActivity.this.getContentView().setVisibility(0);
                }
            }
        }).build());
        getContentView().setVisibility(8);
        this.barcodeLoginFields = new LoginFieldsHelper(bundle);
        connectToWifiAfterEncryptionKnown();
    }

    protected void handleSetupViaCompanionApp(String setupString) throws NumberFormatException {
        this.setupFlowController.switchToState(SetupFlowController.State.FINALIZING_SETUP, SetupFlowController.Transition.PUSH);
        if (!CompanionConstants.SETUP_STRING_WAITING.equals(setupString) && !this.setupStarted) {
            this.setupStarted = true;
            Bundle bundle = SetupHelper.parseBarcodeValue(setupString);
            if (bundle == null) {
                handleSetupError(ErrorCode.SETUP_STRING_INCOMPLETE, R.string.sign_in_failed_tips);
            } else {
                LoginFieldsHelper loginFields = new LoginFieldsHelper(bundle);
                handleSetup(loginFields.username, loginFields.password, loginFields.token, null, false);
            }
        }
    }

    protected void connectToWifiAfterEncryptionKnown() {
        if (this.barcodeLoginFields != null) {
            if (!WifiHelper.getWifiManager(this).isWifiEnabled()) {
                logger.w("Wifi is not enabled.", new Object[0]);
                handleSetupError(ErrorCode.WIFI_ERROR, getResources().getString(ErrorCode.WIFI_ERROR.errorTitleId), null);
                return;
            }
            if (!this.wifiHelper.shouldDetectEncryption(this.barcodeLoginFields.encryption, this.barcodeLoginFields.psk)) {
                this.wifiScanner.stopScanning();
                connectToWifi(this.barcodeLoginFields);
                return;
            }
            List<ScanResult> scanResults = this.wifiScanner.fetchLastestCumulativeScanResults();
            WifiHelper.Encryption encryption = this.wifiHelper.detectEncryptionType(scanResults, this.barcodeLoginFields.ssid);
            if (encryption != null) {
                this.wifiScanner.stopScanning();
                this.barcodeLoginFields.encryption = encryption;
                connectToWifi(this.barcodeLoginFields);
            } else if (this.isLastScan) {
                this.userEventHelper.log(UserEventAction.CONNECTIVITY_WIFI_ENCRYPTION_NOT_DETECTED, UserEventHelper.createEventTuple("l", Long.valueOf(this.afterBarcodeTimer.getTotalElapsedMilliseconds()), new Object[0]));
                logger.d("Could not detect Wifi encryption type; trying WPA %s %s", this.setupTimer, this.afterBarcodeTimer);
                this.barcodeLoginFields.encryption = WifiHelper.Encryption.WPA;
                connectToWifi(this.barcodeLoginFields);
            }
        }
    }

    @VisibleForTesting
    SetupFlowController getSetupFlowControllerForTest() {
        Assert.assertIsTest();
        return this.setupFlowController;
    }

    @VisibleForTesting
    public void setWifiHelperForTest(WifiHelper wifiHelper) {
        Assert.assertIsTest();
        this.wifiHelper = wifiHelper;
    }

    @VisibleForTesting
    protected boolean internalAddGoogleAccount(String username, String password, String token, final String btDeviceForPair, boolean synchronous) {
        boolean accountAdded = AuthUtilsProvider.getInstance().get(this).addGoogleAccount(username, password, token, synchronous, new AuthUtils.AddAccountListener() { // from class: com.google.glass.setup.BaseSetupActivity.6
            @Override // com.google.glass.auth.AuthUtils.AddAccountListener
            public void onAccountNotMatch() {
                BaseSetupActivity.this.handleSetupError(ErrorCode.SETUP_FATAL_ERROR);
            }

            @Override // com.google.glass.auth.AuthUtils.AddAccountListener
            public void onSignInError() {
                BaseSetupActivity.this.handleSetupError(ErrorCode.SETUP_SIGN_IN_ERROR, R.string.sign_in_failed_tips);
            }

            @Override // com.google.glass.auth.AuthUtils.AddAccountListener
            public void onSignIn() {
                BaseSetupActivity.this.onLoginSucceeded(btDeviceForPair);
            }
        });
        if (!accountAdded) {
            handleSetupError(ErrorCode.SETUP_SIGN_IN_ERROR, R.string.sign_in_failed_tips);
        }
        return accountAdded;
    }

    @Override // com.google.glass.connectivity.InetConnectionState.Listener
    public void onConnectivityChanged(boolean isConnected) throws NumberFormatException {
        logger.d("Network is connected:%s", Boolean.valueOf(isConnected));
        this.isNetworkConnected = isConnected;
        if (isConnected && !TextUtils.isEmpty(this.setupStringFromCompanion)) {
            handleSetupViaCompanionApp(this.setupStringFromCompanion);
            this.setupStringFromCompanion = null;
        }
    }

    protected class BluetoothBondStateBroadcastReceiver extends SafeBroadcastReceiver {
        private BluetoothBondStateBroadcastReceiver() {
            super(BluetoothPairingPolicy.ACTION_PAIRED_DEVICE);
        }

        @Override // com.google.glass.util.TimedBroadcastReceiver
        public void onReceiveInternal(Context context, Intent intent) {
            getLogger().i("Received intent %s", intent);
            Bundle bundle = intent.getExtras();
            BluetoothDeviceWrapper bluetoothDeviceWrapper = bundle == null ? null : BluetoothDeviceWrapper.readFromBundle(bundle, BluetoothPairingPolicy.EXTRA_DEVICE);
            if (bluetoothDeviceWrapper != null && bluetoothDeviceWrapper.isPhone() && BaseSetupActivity.this.setupFlowController != null && BaseSetupActivity.this.setupFlowController.getCurrentState() == SetupFlowController.State.IOS_WAIT_FOR_PAIRING) {
                BaseSetupActivity.this.setupFlowController.switchToState(SetupFlowController.State.IOS_TURN_ON_HOTSPOT, SetupFlowController.Transition.PUSH);
                BaseSetupActivity.this.connectivityReceiver.register(BaseSetupActivity.this);
            }
        }

        @Override // com.google.glass.util.SafeBroadcastReceiver
        public FormattingLogger getLogger() {
            return BaseSetupActivity.logger;
        }
    }

    protected class ConnectivityBroadcastReceiver extends SafeBroadcastReceiver {
        private ConnectivityBroadcastReceiver() {
            super("android.net.conn.CONNECTIVITY_CHANGE");
        }

        @Override // com.google.glass.util.TimedBroadcastReceiver
        public void onReceiveInternal(Context context, Intent intent) {
            String action = intent.getAction();
            getLogger().i("Received intent %s", action);
            if ("android.net.conn.CONNECTIVITY_CHANGE".equals(action)) {
                NetworkInfo ni = BaseSetupActivity.this.connectivityManager.getNetworkInfo(7);
                boolean isTethered = ni != null && ni.isConnected();
                getLogger().i("isBluetoothTethered = %s, active network: %s", Boolean.valueOf(isTethered), BaseSetupActivity.this.connectivityManager.getActiveNetworkInfo());
                if (isTethered && BaseSetupActivity.this.setupFlowController != null && BaseSetupActivity.this.setupFlowController.getCurrentState() == SetupFlowController.State.IOS_TURN_ON_HOTSPOT) {
                    BaseSetupActivity.this.getSoundManager().playSound(SoundManager.SoundId.SUCCESS);
                    BaseSetupActivity.this.setupFlowController.switchToState(SetupFlowController.State.IOS_SUCCESSFUL_TETHERED, SetupFlowController.Transition.PUSH);
                }
            }
        }

        @Override // com.google.glass.util.SafeBroadcastReceiver
        public FormattingLogger getLogger() {
            return BaseSetupActivity.logger;
        }
    }

    protected class SetupFlowCallback implements SetupFlowController.CallBack {
        protected SetupFlowCallback() {
        }

        @Override // com.google.glass.setup.SetupFlowController.CallBack
        public boolean onPrepareForSetup(SetupFlowController.SetupMethod setupMethod) throws IllegalAccessException, IllegalArgumentException, InvocationTargetException {
            BaseSetupActivity.this.setupStarted = false;
            BaseSetupActivity.this.setupStringFromCompanion = null;
            switch (setupMethod) {
                case IPHONE:
                    BaseSetupActivity.this.bluetoothBondStateListener.register(BaseSetupActivity.this);
                    break;
                case ANDROID:
                    break;
                case COMPUTER:
                    BaseSetupActivity.this.startBarcodeScanner();
                    BaseSetupActivity.this.startWifiScanner();
                    BaseSetupActivity.this.setupMethodToLog = "c";
                    return true;
                default:
                    return false;
            }
            BaseSetupActivity.this.glassSetupRequestReceiver.register(BaseSetupActivity.this);
            AsyncThreadExecutorManager.Provider.getInstance().get().getSerialExecutor().execute(new Runnable() { // from class: com.google.glass.setup.BaseSetupActivity.SetupFlowCallback.1
                @Override // java.lang.Runnable
                public void run() {
                    BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                    String previousName = adapter == null ? null : adapter.getName();
                    String name = BluetoothDeviceWrapper.buildProvisionalName(BaseSetupActivity.this);
                    if (adapter != null && name != null) {
                        Log.logPii(3, BaseSetupActivity.logger.getTag(), String.format("Renaming bluetooth device from %s to:%s", previousName, name));
                        adapter.setName(name);
                    }
                    BaseSetupActivity.this.bluetoothHelper.makeBluetoothDiscoverable();
                }
            });
            BaseSetupActivity.this.setupMethodToLog = setupMethod == SetupFlowController.SetupMethod.ANDROID ? "a" : "i";
            return true;
        }

        @Override // com.google.glass.setup.SetupFlowController.CallBack
        public void startBarcodeScanner() throws IllegalAccessException, IllegalArgumentException, InvocationTargetException {
            BaseSetupActivity.this.startBarcodeScanner();
            BaseSetupActivity.this.startWifiScanner();
        }

        @Override // com.google.glass.setup.SetupFlowController.CallBack
        public void cancelSetup(SetupFlowController.SetupMethod setupMethod) {
            BaseSetupActivity.this.setupStringFromCompanion = null;
            switch (setupMethod) {
                case IPHONE:
                    BaseSetupActivity.this.bluetoothBondStateListener.unregister(BaseSetupActivity.this);
                    BaseSetupActivity.this.connectivityReceiver.unregister(BaseSetupActivity.this);
                    break;
                case ANDROID:
                    break;
                case COMPUTER:
                    BaseSetupActivity.this.stopWifiScanner();
                    return;
                default:
                    return;
            }
            BaseSetupActivity.this.glassSetupRequestReceiver.unregister(BaseSetupActivity.this);
            AsyncThreadExecutorManager.Provider.getInstance().get().getSerialExecutor().execute(new Runnable() { // from class: com.google.glass.setup.BaseSetupActivity.SetupFlowCallback.2
                @Override // java.lang.Runnable
                public void run() {
                    BaseSetupActivity.this.bluetoothHelper.cancelDiscoverable();
                }
            });
        }

        @Override // com.google.glass.setup.SetupFlowController.CallBack
        public ViewGroup getContainerView() {
            return (ViewGroup) BaseSetupActivity.this.getContentView();
        }

        @Override // com.google.glass.setup.SetupFlowController.CallBack
        public LayoutInflater getLayoutInflater() {
            return BaseSetupActivity.this.getLayoutInflater();
        }

        @Override // com.google.glass.setup.SetupFlowController.CallBack
        public SoundManager getSoundManager() {
            return BaseSetupActivity.this.getSoundManager();
        }
    }

    private final class SetupCompleteBroadcastReceiver extends SafeBroadcastReceiver {
        public SetupCompleteBroadcastReceiver() {
            super(SetupHelper.ACTION_SETUP_COMPLETE);
        }

        @Override // com.google.glass.util.SafeBroadcastReceiver
        protected FormattingLogger getLogger() {
            return BaseSetupActivity.logger;
        }

        @Override // com.google.glass.util.TimedBroadcastReceiver
        public void onReceiveInternal(Context context, Intent intent) {
            if (BaseSetupActivity.this.barcodeLoginFields != null && BaseSetupActivity.this.barcodeLoginFields.enableAdb) {
                BaseSetupActivity.logger.d("Enabling adb after successful device setup", new Object[0]);
                Settings.Global.putInt(BaseSetupActivity.this.getContentResolver(), "adb_enabled", 1);
            }
        }
    }

    protected class GlassSetupRequestBroadcastReceiver extends SafeBroadcastReceiver {
        private GlassSetupRequestBroadcastReceiver() {
            super(CompanionConstants.ACTION_SETUP_GLASS);
        }

        @Override // com.google.glass.util.TimedBroadcastReceiver
        public void onReceiveInternal(Context context, Intent intent) throws NumberFormatException {
            BaseSetupActivity.logger.i("Setup request received.", new Object[0]);
            String action = intent.getAction();
            if (CompanionConstants.ACTION_SETUP_GLASS.equals(action)) {
                BaseSetupActivity.this.setupStringFromCompanion = intent.getStringExtra(CompanionConstants.EXTRA_SETUP_STRING);
                if (BaseSetupActivity.this.isNetworkConnected) {
                    BaseSetupActivity.this.handleSetupViaCompanionApp(BaseSetupActivity.this.setupStringFromCompanion);
                    BaseSetupActivity.this.setupStringFromCompanion = null;
                }
            }
        }

        @Override // com.google.glass.util.SafeBroadcastReceiver
        protected FormattingLogger getLogger() {
            return BaseSetupActivity.logger;
        }
    }

    protected static class LoginFieldsHelper {
        public final String btDeviceForPair;
        public final boolean enableAdb;
        public WifiHelper.Encryption encryption;
        public final String password;
        public final String psk;
        public final String ssid;
        public final String token;
        public final String username;

        public LoginFieldsHelper(Bundle data) {
            this.ssid = data.getString("ssid");
            try {
                this.encryption = WifiHelper.Encryption.valueOf(data.getString(SetupHelper.EXTRA_ENCRYPTION));
            } catch (IllegalArgumentException e) {
                BaseSetupActivity.logger.e(e, "Could not parse encryption value.", new Object[0]);
                this.encryption = null;
            }
            this.psk = data.getString("psk");
            this.username = data.getString("username");
            this.password = data.getString("password");
            this.token = data.getString(SetupHelper.EXTRA_TOKEN);
            this.btDeviceForPair = data.getString(SetupHelper.EXTRA_BT_DEVICE_FOR_PAIR);
            this.enableAdb = data.getBoolean(SetupHelper.EXTRA_ENABLE_ADB, false);
        }
    }
}