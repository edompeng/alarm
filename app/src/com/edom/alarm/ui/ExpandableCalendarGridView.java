package com.edom.alarm.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.GridView;

/**
 * Self-measuring GridView that expands to fit all calendar rows inside a ScrollView
 * without clipping five-row or six-row months at large font scales.
 */
public class ExpandableCalendarGridView extends GridView {

    public ExpandableCalendarGridView(Context context) {
        super(context);
    }

    public ExpandableCalendarGridView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public ExpandableCalendarGridView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int expandSpec = MeasureSpec.makeMeasureSpec(
                Integer.MAX_VALUE >> 2, MeasureSpec.AT_MOST);
        super.onMeasure(widthMeasureSpec, expandSpec);
    }
}
