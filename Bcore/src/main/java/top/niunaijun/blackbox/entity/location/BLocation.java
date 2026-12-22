
package top.niunaijun.blackbox.entity.location;

import android.location.Location;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Parcel;
import android.os.Parcelable;


public class BLocation implements Parcelable {

    private double mLatitude = 0.0;
    private double mLongitude = 0.0;
    private double mAltitude = 0.0f;
    private float mSpeed = 0.0f;
    private float mBearing = 0.0f;
    private float mAccuracy = 0.0f;





    @Override
    public int describeContents() {
        return 0;
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeDouble(this.mLatitude);
        dest.writeDouble(this.mLongitude);
        dest.writeDouble(this.mAltitude);
        dest.writeFloat(this.mSpeed);
        dest.writeFloat(this.mBearing);
        dest.writeFloat(this.mAccuracy);
    }

    public double getLatitude() {
        return mLatitude;
    }

    public double getLongitude() {
        return mLongitude;
    }

    public BLocation() {
    }

    public BLocation(double latitude, double mLongitude) {
        this.mLatitude = latitude;
        this.mLongitude = mLongitude;
    }

    public BLocation(Parcel in) {
        this.mLatitude = in.readDouble();
        this.mLongitude = in.readDouble();
        this.mAltitude = in.readDouble();
        // Must mirror writeToParcel order: speed, bearing, accuracy.
        this.mSpeed = in.readFloat();
        this.mBearing = in.readFloat();
        this.mAccuracy = in.readFloat();
    }

    public boolean isEmpty() {
        return mLatitude == 0 && mLongitude == 0;
    }

    public static final Parcelable.Creator<BLocation> CREATOR = new Parcelable.Creator<BLocation>() {
        @Override
        public BLocation createFromParcel(Parcel source) {
            return new BLocation(source);
        }

        @Override
        public BLocation[] newArray(int size) {
            return new BLocation[size];
        }
    };

    @Override
    public String toString() {
        return "BLocation{" +
                "latitude: " + mLatitude +
                ", longitude: " + mLongitude +
                ", altitude: " + mAltitude +
                ", speed: " + mSpeed +
                ", bearing: " + mBearing +
                ", accuracy: " + mAccuracy +
                '}';
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof BLocation)) return false;
        BLocation other = (BLocation) o;
        return Double.compare(mLatitude, other.mLatitude) == 0
                && Double.compare(mLongitude, other.mLongitude) == 0;
    }

    @Override
    public int hashCode() {
        long la = Double.doubleToLongBits(mLatitude);
        long lo = Double.doubleToLongBits(mLongitude);
        return (int) (la ^ (la >>> 32)) * 31 + (int) (lo ^ (lo >>> 32));
    }

    /** Copy with small stationary drift (metres) and varied accuracy. */
    public Location convert2SystemLocationJittered(String provider, java.util.Random random) {
        double latOffset = (random.nextGaussian() * 1.5) / 111320.0;
        double lonScale = Math.max(0.2, Math.cos(Math.toRadians(mLatitude)));
        double lonOffset = (random.nextGaussian() * 1.5) / (111320.0 * lonScale);
        BLocation copy = new BLocation(mLatitude + latOffset, mLongitude + lonOffset);
        copy.mAccuracy = 8f + random.nextFloat() * 8f;
        return copy.convert2SystemLocation(provider);
    }

    public Location convert2SystemLocation() {
        return convert2SystemLocation(LocationManager.GPS_PROVIDER);
    }

    public Location convert2SystemLocation(String provider) {
        Location location = new Location(
                provider != null ? provider : LocationManager.GPS_PROVIDER);
        location.setLatitude(mLatitude);
        location.setLongitude(mLongitude);
        location.setAltitude(mAltitude);
        location.setSpeed(mSpeed);
        location.setBearing(mBearing);
        location.setAccuracy(mAccuracy > 0 ? mAccuracy : 12f);
        location.setTime(System.currentTimeMillis());
        try {
            location.setElapsedRealtimeNanos(android.os.SystemClock.elapsedRealtimeNanos());
        } catch (Throwable ignored) {
        }
        // isMock stays false: we never mark the virtual fix as mock.
        Bundle extraBundle = new Bundle();
        
        int satelliteCount = 10;
        extraBundle.putInt("satellites", satelliteCount);
        extraBundle.putInt("satellitesvalue", satelliteCount);
        location.setExtras(extraBundle);
        return location;
    }
}
