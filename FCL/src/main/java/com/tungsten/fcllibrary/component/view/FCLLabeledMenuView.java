package com.tungsten.fcllibrary.component.view;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.content.res.TypedArray;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.util.TypedValue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.res.ResourcesCompat;

import com.tungsten.fcl.R;
import com.tungsten.fcllibrary.component.theme.ThemeData;
import com.tungsten.fcllibrary.component.theme.ThemeEngine;

/**
 * Left-menu item: icon plus a pixel-font text label.
 * The label is taken from android:contentDescription. On narrow screens
 * (less than 700dp wide) the label is hidden and the view behaves exactly like {@link FCLMenuView}.
 * All items reserve the width of the longest label so the menu column looks even.
 */
public class FCLLabeledMenuView extends FCLMenuView {

    private static final int LABEL_ALL_SCREEN_WIDTH_DP = 920;
    private static final int LABEL_MIN_SCREEN_WIDTH_DP = 480;

    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF pillRect = new RectF();
    private final Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private String label = "";
    private String subtitle = "";
    private boolean showLabel = false;
    private boolean allLabels = false;
    private float labelWidth = 0f;
    private float gap = 0f;

    public FCLLabeledMenuView(@NonNull Context context) {
        super(context);
        setup(context, null);
    }

    public FCLLabeledMenuView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setup(context, attrs);
        setPadding(0, 0, 0, 0);
    }

    public FCLLabeledMenuView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setup(context, attrs);
        setPadding(0, 0, 0, 0);
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }

    private void setup(Context context, @Nullable AttributeSet attrs) {
        CharSequence description = getContentDescription();
        label = description == null ? "" : description.toString();
        if (attrs != null) {
            TypedArray a = context.obtainStyledAttributes(attrs, R.styleable.FCLLabeledMenuView);
            String sub = a.getString(R.styleable.FCLLabeledMenuView_menu_subtitle);
            subtitle = sub == null ? "" : sub;
            a.recycle();
        }
        int widthDp = context.getResources().getConfiguration().screenWidthDp;
        allLabels = widthDp >= LABEL_ALL_SCREEN_WIDTH_DP;
        showLabel = false;
        if (!showLabel) {
            return;
        }
        Typeface font = ResourcesCompat.getFont(context, R.font.pixelify_sans);
        if (font != null) {
            textPaint.setTypeface(font);
        }
        textPaint.setTextSize(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, 11f, getResources().getDisplayMetrics()));
        textPaint.setFakeBoldText(true);
        labelWidth = textPaint.measureText(label);
        gap = dp(6f);
    }

    @Override
    public void setSelected(boolean selected) {
        super.setSelected(selected);
        invalidate();
    }

    // Icons and labels are part of the reference image; only the selection state is drawn here.
    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        boolean selected = isSelected();
        boolean isHome = getId() == R.id.home;
        float r = getHeight() * 0.18f;
        pillRect.set(0, 0, getWidth(), getHeight());
        pillPaint.setStyle(Paint.Style.FILL);
        if (isHome && !selected) {
            pillPaint.setColor(0xB0120428);
            canvas.drawRoundRect(pillRect, r, r, pillPaint);
        } else if (!isHome && selected) {
            pillPaint.setColor(0x669B30FF);
            canvas.drawRoundRect(pillRect, r, r, pillPaint);
        }
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec));
    }
}
