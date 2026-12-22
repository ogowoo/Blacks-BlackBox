package top.niunaijun.blackbox.fake.device;

import android.telephony.CellIdentityNr;
import android.telephony.CellInfo;
import android.telephony.CellInfoNr;
import android.telephony.CellSignalStrength;
import android.telephony.CellSignalStrengthNr;
import android.telephony.ServiceState;
import android.telephony.SignalStrength;
import android.telephony.SubscriptionInfo;
import android.telephony.TelephonyDisplayInfo;
import android.telephony.TelephonyManager;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import top.niunaijun.blackbox.utils.Slog;

/**
 * Synthesizes telephony objects (signal strength, cell info, service
 * state, subscription) that agree with the carrier preset, so no surface
 * leaks the host carrier while a preset is active. Construction is
 * reflective because these classes have no public constructors; every
 * builder returns null on failure and callers fall back safely.
 */
public final class TelephonySynth {
    private static final String TAG = "TelephonySynth";

    /** The one virtual subscription id used everywhere. */
    public static final int VIRTUAL_SUB_ID = 1;

    // A healthy NR signal: level 4-ish, consistent across every surface.
    private static final int SS_RSRP = -85;
    private static final int SS_RSRQ = -11;
    private static final int SS_SINR = 12;

    private TelephonySynth() {
    }

    private static <T> T construct(Class<T> clazz) {
        try {
            Constructor<T> ctor = clazz.getDeclaredConstructor();
            ctor.setAccessible(true);
            return ctor.newInstance();
        } catch (Throwable e) {
            Slog.w(TAG, "construct " + clazz.getSimpleName() + " failed: " + e.getMessage());
            return null;
        }
    }

    private static void set(Object target, Object value, String... fieldNames) {
        for (String name : fieldNames) {
            if (VirtualEnvironment.setField(target, name, value)) {
                return;
            }
        }
    }

    public static CellSignalStrengthNr cellSignalStrengthNr() {
        CellSignalStrengthNr ss = construct(CellSignalStrengthNr.class);
        if (ss == null) return null;
        set(ss, SS_RSRP, "mSsRsrp");
        set(ss, SS_RSRQ, "mSsRsrq");
        set(ss, SS_SINR, "mSsSinr");
        set(ss, Integer.MAX_VALUE, "mCsiRsrp");
        set(ss, Integer.MAX_VALUE, "mCsiRsrq");
        set(ss, Integer.MAX_VALUE, "mCsiSinr");
        set(ss, 0, "mCsiCqiTableIndex");
        set(ss, new ArrayList<Integer>(), "mCsiCqiReport");
        set(ss, Integer.MAX_VALUE, "mTimingAdvanceMicros");
        return ss;
    }

    public static SignalStrength signalStrength() {
        CellSignalStrengthNr nr = cellSignalStrengthNr();
        if (nr == null) return null;
        List<CellSignalStrength> list = new ArrayList<>();
        list.add(nr);
        // SignalStrength(List<CellSignalStrength>) is the modern hidden ctor.
        try {
            Constructor<SignalStrength> ctor =
                    SignalStrength.class.getDeclaredConstructor(List.class);
            ctor.setAccessible(true);
            return ctor.newInstance(list);
        } catch (Throwable ignored) {
        }
        SignalStrength ss = construct(SignalStrength.class);
        if (ss == null) return null;
        set(ss, list, "mCellSignalStrengths");
        set(ss, System.currentTimeMillis(), "mTimestamp");
        return ss;
    }

    /** One registered NR cell whose PLMN matches the carrier preset. */
    public static List<CellInfo> cellInfoList(VirtualParamsManager.Carrier carrier) {
        CellIdentityNr identity = construct(CellIdentityNr.class);
        CellSignalStrengthNr ss = cellSignalStrengthNr();
        CellInfoNr info = construct(CellInfoNr.class);
        if (identity == null || ss == null || info == null) {
            return null;
        }
        set(identity, carrier.mccString(), "mMccStr");
        set(identity, carrier.mncString(), "mMncStr");
        set(identity, 0x2a4b1c3dL, "mNci");
        set(identity, 123, "mPci");
        set(identity, 0x1c3d, "mTac");
        set(identity, 630720, "mNrarfcn");
        set(identity, new int[]{78}, "mBands");
        set(identity, carrier.operatorName, "mOperatorAlphaLong");
        set(identity, carrier.operatorName, "mOperatorAlphaShort");
        set(info, identity, "mCellIdentityNr");
        set(info, ss, "mCellSignalStrengthNr");
        // CellInfo base fields: registered, fresh timestamp.
        set(info, true, "mRegistered");
        set(info, CellInfo.CONNECTION_PRIMARY_SERVING, "mCellConnectionStatus");
        set(info, System.nanoTime(), "mTimeStamp");
        set(info, System.currentTimeMillis(), "mTimeStampMillis");
        return Collections.singletonList((CellInfo) info);
    }

    public static ServiceState serviceState(VirtualParamsManager.Carrier carrier) {
        ServiceState state = new ServiceState();
        try {
            // Hidden setters where present, fields as fallback.
            invokeIfPresent(state, "setState", ServiceState.STATE_IN_SERVICE);
            invokeIfPresent(state, "setDataRegState", ServiceState.STATE_IN_SERVICE);
            invokeIfPresent(state, "setOperatorName",
                    carrier.operatorName, carrier.operatorName, carrier.mccMnc);
        } catch (Throwable ignored) {
        }
        set(state, ServiceState.STATE_IN_SERVICE, "mVoiceRegState", "mState");
        set(state, ServiceState.STATE_IN_SERVICE, "mDataRegState");
        set(state, carrier.operatorName, "mOperatorAlphaLong");
        set(state, carrier.operatorName, "mOperatorAlphaShort");
        set(state, carrier.mccMnc, "mOperatorNumeric");
        set(state, carrier.mccMnc, "mDataOperatorNumeric");
        set(state, carrier.operatorName, "mDataOperatorAlphaLong");
        set(state, carrier.operatorName, "mDataOperatorAlphaShort");
        set(state, false, "mIsManualNetworkSelection");
        set(state, false, "mRoaming");
        set(state, false, "mDataRoaming");
        set(state, carrier.networkType, "mRilVoiceRadioTechnology");
        set(state, carrier.networkType, "mRilDataRadioTechnology");
        set(state, TelephonyManager.NETWORK_TYPE_LTE, "mVoiceNetworkType");
        set(state, carrier.networkType, "mDataNetworkType");
        return state;
    }

    private static void invokeIfPresent(Object target, String name, Object... args) {
        Class<?>[] types = new Class<?>[args.length];
        for (int i = 0; i < args.length; i++) {
            types[i] = args[i] instanceof Integer ? int.class
                    : args[i] instanceof Boolean ? boolean.class
                    : args[i].getClass();
        }
        java.lang.reflect.Method m = VirtualEnvironment.findMethod(target.getClass(), name, types);
        if (m != null) {
            try {
                m.invoke(target, args);
            } catch (Throwable ignored) {
            }
        }
    }

    public static TelephonyDisplayInfo displayInfo(VirtualParamsManager.Carrier carrier) {
        TelephonyDisplayInfo info = construct(TelephonyDisplayInfo.class);
        if (info == null) return null;
        set(info, carrier.networkType, "mNetworkType");
        set(info, 0 /* OVERRIDE_NETWORK_TYPE_NONE */, "mOverrideNetworkType");
        set(info, false, "mIsRoaming");
        return info;
    }

    /** The single virtual subscription matching the carrier preset. */
    public static SubscriptionInfo subscriptionInfo(VirtualParamsManager.Carrier carrier) {
        SubscriptionInfo info = construct(SubscriptionInfo.class);
        if (info == null) return null;
        set(info, VIRTUAL_SUB_ID, "mId");
        set(info, carrier.iccid(), "mIccId");
        set(info, 0, "mSimSlotIndex");
        set(info, carrier.operatorName, "mDisplayName");
        set(info, carrier.operatorName, "mCarrierName");
        set(info, 0 /* NAME_SOURCE_CARRIER */, "mNameSource");
        set(info, 0xff2196f3, "mIconTint");
        set(info, carrier.phoneNumber(), "mNumber");
        set(info, 0 /* DATA_ROAMING_DISABLE */, "mDataRoaming");
        set(info, carrier.mcc(), "mMcc");
        set(info, carrier.mnc(), "mMnc");
        set(info, carrier.mccString(), "mMccString");
        set(info, carrier.mncString(), "mMncString");
        set(info, carrier.countryIso, "mCountryIso");
        set(info, carrier.iccid(), "mCardString");
        set(info, 0, "mCardId");
        set(info, false, "mIsEmbedded");
        set(info, 0, "mProfileClass");
        set(info, 0 /* SUBSCRIPTION_TYPE_LOCAL_SIM */, "mSubscriptionType");
        set(info, false, "mIsOpportunistic");
        set(info, 0, "mCarrierId");
        set(info, false, "mAreUiccApplicationsEnabled");
        set(info, 0, "mPortIndex");
        set(info, 0, "mUsageSetting");
        return info;
    }

    public static List<SubscriptionInfo> subscriptionList(VirtualParamsManager.Carrier carrier) {
        SubscriptionInfo info = subscriptionInfo(carrier);
        if (info == null) return null;
        return Collections.singletonList(info);
    }
}
