package top.niunaijun.blackbox.utils.compat;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import black.android.content.pm.BRParceledListSlice;

public class ParceledListSliceCompat {

	public static boolean isReturnParceledListSlice(Method method) {
		Class<?> sliceClass = BRParceledListSlice.getRealClass();
		return method != null && sliceClass != null
				&& sliceClass.isAssignableFrom(method.getReturnType());
	}

	public static boolean isParceledListSlice(Object obj) {
		Class<?> sliceClass = BRParceledListSlice.getRealClass();
		return obj != null && sliceClass != null && sliceClass.isInstance(obj);
	}

	public static Object create(List<?> list) {
		if (list == null) {
			list = new ArrayList<>();
		}
		Object slice = BRParceledListSlice.get()._new(list);
		if (slice != null) {
			return slice;
		} else {
			slice = BRParceledListSlice.get()._new();
		}
		for (Object item : list) {
			BRParceledListSlice.get(slice).append(item);
		}
		BRParceledListSlice.get(slice).setLastSlice(true);
		return slice;
	}

	/**
	 * Create a list-slice matching the proxied method's declared return type.
	 *
	 * Android 17 changed IPackageManager.getInstalledPackages to return
	 * android.content.pm.PackageInfoList (a ParceledListSlice subclass)
	 * instead of ParceledListSlice itself; returning the base class makes
	 * the framework proxy throw ClassCastException. Other list methods
	 * (getInstalledApplications, queryIntentActivities, ...) still return
	 * ParceledListSlice, so adapt per-method rather than by SDK level.
	 */
	public static Object create(Method method, List<?> list) {
		if (list == null) {
			list = new ArrayList<>();
		}
		if (method == null) {
			return create(list);
		}
		Class<?> returnType = method.getReturnType();
		if (List.class.isAssignableFrom(returnType)) {
			return list;
		}
		Class<?> sliceClass = BRParceledListSlice.getRealClass();
		if (sliceClass == null || returnType == sliceClass
				|| !sliceClass.isAssignableFrom(returnType)) {
			return create(list);
		}
		// Subclass return type (e.g. PackageInfoList on Android 17):
		// instantiate that exact class reflectively.
		try {
			try {
				Constructor<?> ctor = returnType.getDeclaredConstructor(List.class);
				ctor.setAccessible(true);
				Object slice = ctor.newInstance(list);
				try {
					Method setLast = returnType.getMethod("setLastSlice", boolean.class);
					setLast.setAccessible(true);
					setLast.invoke(slice, true);
				} catch (Throwable ignored) {
				}
				return slice;
			} catch (NoSuchMethodException e) {
				Constructor<?> ctor = returnType.getDeclaredConstructor();
				ctor.setAccessible(true);
				Object slice = ctor.newInstance();
				Method append = returnType.getMethod("append", Object.class);
				append.setAccessible(true);
				for (Object item : list) {
					append.invoke(slice, item);
				}
				Method setLast = returnType.getMethod("setLastSlice", boolean.class);
				setLast.setAccessible(true);
				setLast.invoke(slice, true);
				return slice;
			}
		} catch (Throwable t) {
			// Last resort: base slice (pre-17 behaviour).
			return create(list);
		}
	}
}
