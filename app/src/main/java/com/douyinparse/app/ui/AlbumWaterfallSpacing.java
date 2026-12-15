package com.douyinparse.app.ui;

import android.graphics.Rect;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.StaggeredGridLayoutManager;

/** 两列等宽瀑布流的统一间距，避免卡片边缘贴在一起。 */
public class AlbumWaterfallSpacing extends RecyclerView.ItemDecoration {

    private final int spacing;

    public AlbumWaterfallSpacing(int spacingPx) {
        this.spacing = spacingPx;
    }

    @Override
    public void getItemOffsets(@NonNull Rect outRect, @NonNull View view,
                              @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
        int position = parent.getChildAdapterPosition(view);
        int spanIndex = 0;
        RecyclerView.LayoutParams params = (RecyclerView.LayoutParams) view.getLayoutParams();
        if (params instanceof StaggeredGridLayoutManager.LayoutParams) {
            spanIndex = ((StaggeredGridLayoutManager.LayoutParams) params).getSpanIndex();
        }

        outRect.top = spacing;
        outRect.bottom = spacing;
        if (spanIndex == 0) {
            outRect.left = 0;
            outRect.right = spacing / 2;
        } else {
            outRect.left = spacing / 2;
            outRect.right = 0;
        }
    }
}
