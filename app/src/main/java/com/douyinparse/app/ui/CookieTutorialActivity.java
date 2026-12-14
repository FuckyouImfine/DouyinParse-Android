package com.douyinparse.app.ui;

import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.douyinparse.app.R;
import com.douyinparse.app.databinding.ActivityCookieTutorialBinding;

/** 手动获取 Cookie 的步骤说明页。 */
public class CookieTutorialActivity extends AppCompatActivity {

    private ActivityCookieTutorialBinding b;

    private static final int[] STEPS = {
            R.string.cookie_tutorial_step_1,
            R.string.cookie_tutorial_step_2,
            R.string.cookie_tutorial_step_3,
            R.string.cookie_tutorial_step_4,
            R.string.cookie_tutorial_step_5,
            R.string.cookie_tutorial_step_6,
            R.string.cookie_tutorial_step_7
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        b = ActivityCookieTutorialBinding.inflate(getLayoutInflater());
        setContentView(b.getRoot());
        b.tutorialBack.setOnClickListener(v -> finish());
        b.tutorialAction.setOnClickListener(v -> finish());
        buildSteps();
    }

    private void buildSteps() {
        b.tutorialSteps.removeAllViews();
        for (int i = 0; i < STEPS.length; i++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.TOP);
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            rowParams.topMargin = dp(i == 0 ? 0 : 12);
            row.setLayoutParams(rowParams);

            TextView number = new TextView(this);
            LinearLayout.LayoutParams numberParams = new LinearLayout.LayoutParams(dp(24), dp(24));
            number.setLayoutParams(numberParams);
            number.setBackgroundResource(R.drawable.bg_pill_brand);
            number.setGravity(Gravity.CENTER);
            number.setText(String.valueOf(i + 1));
            number.setTextColor(ContextCompat.getColor(this, R.color.brand));
            number.setTextSize(10);
            number.setTypeface(number.getTypeface(), android.graphics.Typeface.BOLD);
            row.addView(number);

            TextView text = new TextView(this);
            LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            textParams.setMarginStart(dp(10));
            text.setLayoutParams(textParams);
            text.setText(STEPS[i]);
            text.setTextColor(ContextCompat.getColor(this, R.color.ink_2));
            text.setTextSize(12.5f);
            text.setLineSpacing(dp(2), 1f);
            row.addView(text);

            b.tutorialSteps.addView(row);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}