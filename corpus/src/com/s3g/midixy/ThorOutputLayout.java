package com.s3g.midixy;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

/** Native controls positioned in the same upper-screen Output grid as TRKR. */
final class ThorOutputLayout extends FrameLayout {
    private static final int VIEW_WIDTH = 1884;
    private final int referenceHeight;

    ThorOutputLayout(Context context, int referenceHeight) {
        super(context);
        this.referenceHeight = referenceHeight;
    }

    private static final class Cell extends LayoutParams {
        final int x, y, w, h;
        Cell(int x, int y, int w, int h) {
            super(0, 0);
            this.x = x; this.y = y; this.w = w; this.h = h;
        }
    }

    void place(View view, int x, int y, int w, int h) { addView(view, new Cell(x, y, w, h)); }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        float sx = MeasureSpec.getSize(widthSpec) / (float) VIEW_WIDTH;
        float sy = MeasureSpec.getSize(heightSpec) / (float) referenceHeight;
        for (int i = 0; i < getChildCount(); ++i) {
            View child = getChildAt(i);
            Cell cell = (Cell) child.getLayoutParams();
            cell.leftMargin = Math.round(cell.x * sx);
            cell.topMargin = Math.round(cell.y * sy);
            cell.width = Math.round((cell.x + cell.w) * sx) - cell.leftMargin;
            cell.height = Math.round((cell.y + cell.h) * sy) - cell.topMargin;
            if (child instanceof LinearLayout && ((LinearLayout) child).getOrientation() == LinearLayout.HORIZONTAL) {
                LinearLayout row = (LinearLayout) child;
                for (int j = 0; j < row.getChildCount(); ++j) {
                    LinearLayout.LayoutParams item = (LinearLayout.LayoutParams) row.getChildAt(j).getLayoutParams();
                    item.leftMargin = j == 0 ? 0 : Math.round(20 * sx);
                    item.topMargin = item.bottomMargin = 0;
                    item.height = -1;
                }
            }
        }
        super.onMeasure(widthSpec, heightSpec);
    }
}
