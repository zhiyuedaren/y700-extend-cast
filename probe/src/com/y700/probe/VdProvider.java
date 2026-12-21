package com.y700.probe;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;

/**
 * 只为把守护进程的 Binder 交给 App 进程而存在。
 * App 不能直接 ServiceManager.getService（hidden API 被拦），所以守护进程主动
 * 通过 ContentResolver.call() 调这里，在 extras 里带上自己的 IBinder。
 */
public class VdProvider extends ContentProvider {
    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if ("handover".equals(method) && extras != null) {
            IBinder b = extras.getBinder("binder");
            if (b != null) {
                VdBridge.onBinder(b);
            }
        }
        return new Bundle();
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs,
            String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
