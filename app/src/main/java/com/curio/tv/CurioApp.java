package com.curio.tv;

import android.app.Application;
import android.content.Context;

import androidx.appcompat.app.AppCompatDelegate;

/**
 * 主题要在任何界面被渲染之前定下来，所以放在 Application 里。
 *
 * 资源是两套：values/ 是黑（默认那套），values-notnight/ 是白。
 * AppCompatDelegate 把「夜间模式」映射成 uiMode，于是：
 *   MODE_NIGHT_YES -> 走 values/          -> 黑
 *   MODE_NIGHT_NO  -> 走 values-notnight/ -> 白
 *
 * Activity 的 configChanges 里带了 uiMode，系统不会自己重建界面，
 * 所以切换时由 MainActivity 手动 recreate()。
 */
public class CurioApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        apply(this);
    }

    /** 按存下来的偏好设一次全局夜间模式。 */
    static void apply(Context c) {
        boolean dark = new Prefs(c).darkTheme();
        AppCompatDelegate.setDefaultNightMode(
                dark ? AppCompatDelegate.MODE_NIGHT_YES : AppCompatDelegate.MODE_NIGHT_NO);
    }
}
