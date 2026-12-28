package com.douyinparse.app.ui;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.douyinparse.app.MainActivity;
import com.douyinparse.app.R;
import com.douyinparse.app.databinding.FragmentHistoryBinding;
import com.douyinparse.app.history.HistoryAdapter;
import com.douyinparse.app.history.HistoryRecord;
import com.douyinparse.app.history.HistoryStore;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 本地解析历史：搜索、点按优先读取解析缓存、长按删除、清空（删除/清空历史不影响解析缓存）。 */
public class HistoryFragment extends Fragment {

    private FragmentHistoryBinding b;
    private HistoryAdapter adapter;
    private String query = "";

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        b = FragmentHistoryBinding.inflate(inflater, container, false);
        return b.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        ScreenInsets.appendBottomInset(b.getRoot());

        adapter = new HistoryAdapter(new HistoryAdapter.Listener() {
            @Override
            public void onClick(HistoryRecord record) {
                if (getActivity() instanceof MainActivity) {
                    ((MainActivity) getActivity()).openHistoryLink(record.url);
                }
            }

            @Override
            public void onLongClick(HistoryRecord record) {
                confirmDelete(record);
            }
        });
        b.historyList.setLayoutManager(new LinearLayoutManager(requireContext()));
        b.historyList.setAdapter(adapter);

        b.btnHistoryClear.setOnClickListener(v -> confirmClear());
        b.historySearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                query = s == null ? "" : s.toString().trim();
                reload();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        reload();
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (!hidden) {
            reload();
        }
    }

    private void reload() {
        if (b == null) {
            return;
        }
        List<HistoryRecord> all = HistoryStore.load(requireContext());
        List<HistoryRecord> filtered = new ArrayList<>();
        String needle = query.toLowerCase(Locale.ROOT);
        for (HistoryRecord record : all) {
            if (needle.isEmpty()
                    || contains(record.title, needle)
                    || contains(record.author, needle)) {
                filtered.add(record);
            }
        }
        adapter.submit(filtered);

        boolean empty = filtered.isEmpty();
        b.historyEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        b.historyList.setVisibility(empty ? View.GONE : View.VISIBLE);
        b.btnHistoryClear.setEnabled(!all.isEmpty());
        b.btnHistoryClear.setAlpha(all.isEmpty() ? 0.4f : 1f);
    }

    private static boolean contains(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    private void confirmDelete(HistoryRecord record) {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.history_delete_title)
                .setMessage(R.string.history_delete_message)
                .setNegativeButton(R.string.album_cancel, null)
                .setPositiveButton(R.string.history_delete, (dialog, which) -> {
                    HistoryStore.delete(requireContext(), record.awemeId);
                    reload();
                    Toast.makeText(requireContext(), R.string.history_deleted,
                            Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    private void confirmClear() {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.history_clear_title)
                .setMessage(R.string.history_clear_message)
                .setNegativeButton(R.string.album_cancel, null)
                .setPositiveButton(R.string.history_clear, (dialog, which) -> {
                    HistoryStore.clear(requireContext());
                    reload();
                    Toast.makeText(requireContext(), R.string.history_cleared,
                            Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        b = null;
    }
}
