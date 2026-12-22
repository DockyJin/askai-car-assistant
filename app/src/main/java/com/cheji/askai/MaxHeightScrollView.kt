package com.cheji.askai

import android.content.Context
import android.util.AttributeSet
import android.widget.ScrollView

/** 回答太长时卡片不再变高，改为在框内滚动。 */
class MaxHeightScrollView(context: Context, attrs: AttributeSet?) : ScrollView(context, attrs) {
    private val maxHeightPx = (220 * resources.displayMetrics.density).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST))
    }
}
