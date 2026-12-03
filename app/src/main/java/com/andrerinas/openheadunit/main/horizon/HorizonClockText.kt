package com.andrerinas.openheadunit.main.horizon

import android.content.Context
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView

/** The Horizon clock: "8:25 PM" with the AM/PM small, as in the design; whatever sets the time. */
class HorizonClockText @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    AppCompatTextView(context, attrs) {

    override fun setText(text: CharSequence?, type: BufferType?) {
        val plain = text?.toString()
        val space = plain?.lastIndexOf(' ') ?: -1
        if (plain == null || space <= 0 || text is Spanned) {
            super.setText(text, type)
            return
        }
        val styled = SpannableString(plain).apply {
            setSpan(RelativeSizeSpan(0.34f), space, plain.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        super.setText(styled, BufferType.SPANNABLE)
    }
}
