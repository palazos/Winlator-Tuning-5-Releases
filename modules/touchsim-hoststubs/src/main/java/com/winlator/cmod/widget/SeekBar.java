package com.winlator.cmod.widget;

import android.content.Context;
import android.util.AttributeSet;

import androidx.appcompat.widget.AppCompatImageView;

public class SeekBar extends AppCompatImageView {
    public SeekBar(Context context) { super(context); }
    public SeekBar(Context context, AttributeSet attrs) { super(context, attrs); }

    public float getMinValue() { return 0f; }
    public void setMinValue(float minValue) {}
    public float getMaxValue() { return 0f; }
    public void setMaxValue(float maxValue) {}
    public float getStep() { return 1f; }
    public void setStep(float step) {}
    public float getValue() { return 0f; }
    public void setValue(float value) {}
    public void setShowValue(boolean showValue) {}
    public void setOnValueChangeListener(OnValueChangeListener listener) {}

    public interface OnValueChangeListener {
        void onValueChangeListener(SeekBar seekBar, float value, boolean isFinal);
    }
}
