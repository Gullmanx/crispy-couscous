package com.google.glass.setup;

import android.content.ContentResolver;
import android.os.AsyncTask;
import android.text.TextUtils;
import com.google.android.gsf.GservicesKeys;
import com.google.glass.locale.LocaleProvider;
import com.google.glass.logging.FormattingLogger;
import com.google.glass.logging.FormattingLoggers;
import com.google.glass.net.ProtoRequestDispatcher;
import com.google.glass.net.ProtoResponseHandler;
import com.google.glass.net.ServerConstants;
import com.google.glass.protobuf.ProtoParser;
import com.google.glass.util.SettingsSecure;
import com.google.googlex.glass.common.proto.BuildNano;
import com.google.googlex.glass.common.proto.SetupNano;

/* loaded from: classes.dex */
class SetupUserAccountTask extends AsyncTask<ContentResolver, Void, String> {
    private static final FormattingLogger logger = FormattingLoggers.getContextLogger();
    private Integer buildType;
    private final ProtoResponseHandler<SetupNano.SetupUserAccountResponse> handler;
    private String majorVersion;
    private final ProtoRequestDispatcher requestDispatcher;
    private final String serialNumber;
    private final String softwareVersion;
    private final String wifiMacAddress;

    SetupUserAccountTask(String serialNumber, String softwareVersion, String buildTypeString, String majorVersion, String wifiMacAddress, ProtoRequestDispatcher requestDispatcher, ProtoResponseHandler<SetupNano.SetupUserAccountResponse> handler) {
        this.serialNumber = serialNumber;
        this.softwareVersion = softwareVersion;
        this.majorVersion = majorVersion;
        this.wifiMacAddress = wifiMacAddress;
        this.requestDispatcher = requestDispatcher;
        this.handler = handler;
        if (!TextUtils.isEmpty(buildTypeString)) {
            if (buildTypeString.toUpperCase().equals("ENG")) {
                this.buildType = 2;
                return;
            }
            if (buildTypeString.toUpperCase().equals("USER")) {
                this.buildType = 0;
            } else if (buildTypeString.toUpperCase().equals("USERDEBUG")) {
                this.buildType = 1;
            } else {
                logger.e("Unsupported build type [buildType=%s]", buildTypeString);
            }
        }
    }

    /* JADX INFO: Access modifiers changed from: protected */
    @Override // android.os.AsyncTask
    public String doInBackground(ContentResolver... params) {
        return new SettingsSecure(params[0]).getString(GservicesKeys.ANDROID_ID);
    }

    /* JADX INFO: Access modifiers changed from: protected */
    @Override // android.os.AsyncTask
    public void onPostExecute(String deviceId) {
        SetupNano.SetupUserAccountRequest request = new SetupNano.SetupUserAccountRequest();
        request.setDeviceId(deviceId);
        if (!TextUtils.isEmpty(this.serialNumber)) {
            request.setSerialNumber(this.serialNumber);
        }
        if (!TextUtils.isEmpty(this.wifiMacAddress)) {
            request.setWifiMacAddress(this.wifiMacAddress);
        }
        if (!TextUtils.isEmpty(this.softwareVersion) || !TextUtils.isEmpty(this.majorVersion) || this.buildType != null) {
            BuildNano.Build build = new BuildNano.Build();
            if (!TextUtils.isEmpty(this.softwareVersion)) {
                build.setBuildDisplayId(this.softwareVersion);
            }
            if (!TextUtils.isEmpty(this.majorVersion)) {
                build.setBuildVersion(this.majorVersion);
            }
            if (this.buildType != null) {
                build.setBuildType(this.buildType.intValue());
            }
            request.setBuild(build);
        }
        request.setLocale(LocaleProvider.getInstance().get().toString());
        ProtoParser<SetupNano.SetupUserAccountResponse> parser = new ProtoParser<>(new ProtoParser.Provider<SetupNano.SetupUserAccountResponse>() { // from class: com.google.glass.setup.SetupUserAccountTask.1
            /* JADX WARN: Can't rename method to resolve collision */
            @Override // com.google.glass.protobuf.ProtoParser.Provider
            public SetupNano.SetupUserAccountResponse provide() {
                return new SetupNano.SetupUserAccountResponse();
            }
        });
        this.requestDispatcher.dispatch(ServerConstants.Action.SETUP_USER_ACCOUNT, request, true, parser, this.handler);
    }
}