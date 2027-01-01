package com.edom.alarm.ui;

import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;

/**
 * Shared native-framework accessibility delegate helpers for exposing semantic
 * roles and localized action labels without AndroidX dependencies.
 */
final class AccessibilityHelper {

    private AccessibilityHelper() {
    }

    static void applyButtonRole(View view, CharSequence clickActionLabel) {
        applyButtonRole(view, clickActionLabel, null);
    }

    static void applyButtonRole(
            View view, CharSequence clickActionLabel, CharSequence longClickActionLabel) {
        if (view == null) {
            return;
        }
        view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(Button.class.getName());
                if (clickActionLabel != null && clickActionLabel.length() > 0) {
                    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                            AccessibilityNodeInfo.ACTION_CLICK, clickActionLabel));
                }
                if (longClickActionLabel != null && longClickActionLabel.length() > 0) {
                    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                            AccessibilityNodeInfo.ACTION_LONG_CLICK, longClickActionLabel));
                }
            }
        });
    }

    static void clearAccessibilityDelegate(View view) {
        if (view != null) {
            view.setAccessibilityDelegate(null);
        }
    }
}
