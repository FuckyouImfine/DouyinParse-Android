package com.douyinparse.app;

import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentTransaction;

import com.douyinparse.app.databinding.ActivityMainBinding;
import com.douyinparse.app.ui.HistoryFragment;
import com.douyinparse.app.ui.ParseFragment;
import com.douyinparse.app.ui.SettingsFragment;

public class MainActivity extends AppCompatActivity {

    private static final String[] TAGS = {"parse", "history", "settings"};
    private static final int[] NAV_IDS = {R.id.nav_parse, R.id.nav_history, R.id.nav_settings};

    private ActivityMainBinding binding;
    private final Fragment[] fragments = new Fragment[3];
    private int currentIndex = -1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        fragments[0] = findOrCreate(TAGS[0], ParseFragment::new);
        fragments[1] = findOrCreate(TAGS[1], HistoryFragment::new);
        fragments[2] = findOrCreate(TAGS[2], SettingsFragment::new);

        for (int i = 0; i < NAV_IDS.length; i++) {
            final int index = i;
            binding.bottomNav.findViewById(NAV_IDS[i]).setOnClickListener(v -> selectTab(index));
        }
        binding.bottomNav.findViewById(NAV_IDS[0]).setClickable(true);
        showTab(0);
        applyNav(0);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (currentIndex != 0) {
                    selectTab(0);
                } else {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                }
            }
        });

        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(@NonNull Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    public void selectTab(int index) {
        if (index < 0 || index >= fragments.length) {
            return;
        }
        showTab(index);
        applyNav(index);
    }

    /** 历史页点按一条记录：切到解析页并立刻重新解析。 */
    public void openHistoryLink(String url) {
        if (url == null || url.trim().isEmpty()) {
            return;
        }
        selectTab(0);
        if (fragments[0] instanceof ParseFragment) {
            ((ParseFragment) fragments[0]).parseLink(url);
        }
    }

    private Fragment findOrCreate(String tag, java.util.function.Supplier<Fragment> factory) {
        Fragment existing = getSupportFragmentManager().findFragmentByTag(tag);
        return existing != null ? existing : factory.get();
    }

    private void showTab(int index) {
        if (currentIndex == index) {
            return;
        }
        FragmentTransaction transaction = getSupportFragmentManager().beginTransaction();
        for (int i = 0; i < fragments.length; i++) {
            Fragment fragment = fragments[i];
            if (fragment.isAdded()) {
                if (i == index) {
                    transaction.show(fragment);
                } else {
                    transaction.hide(fragment);
                }
            } else {
                transaction.add(R.id.container, fragment, TAGS[i]);
                if (i != index) {
                    transaction.hide(fragment);
                }
            }
        }
        transaction.commitNow();
        currentIndex = index;
    }

    private void applyNav(int index) {
        for (int i = 0; i < NAV_IDS.length; i++) {
            View item = binding.bottomNav.findViewById(NAV_IDS[i]);
            boolean selected = i == index;
            item.setBackgroundResource(selected ? R.drawable.bg_tab_pill : android.R.color.transparent);
            int color = ContextCompat.getColor(this, selected ? R.color.brand : R.color.ink_3);
            TextView label = item.findViewById(
                    i == 0 ? R.id.nav_parse_label
                            : i == 1 ? R.id.nav_history_label : R.id.nav_settings_label);
            ImageView icon = item.findViewById(
                    i == 0 ? R.id.nav_parse_icon
                            : i == 1 ? R.id.nav_history_icon : R.id.nav_settings_icon);
            label.setTextColor(color);
            icon.setImageTintList(ColorStateList.valueOf(color));
        }
    }

    private void handleIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        String text = null;
        if (Intent.ACTION_SEND.equals(action)) {
            text = intent.getStringExtra(Intent.EXTRA_TEXT);
        } else if (Intent.ACTION_VIEW.equals(action) && intent.getDataString() != null) {
            text = intent.getDataString();
        }
        if (text == null || text.trim().isEmpty()) {
            return;
        }
        if (fragments[0] instanceof ParseFragment) {
            ((ParseFragment) fragments[0]).fillLink(text);
        }
        selectTab(0);
    }
}