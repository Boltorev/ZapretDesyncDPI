package com.zapret.byedpi.ui

import com.zapret.byedpi.core.ThemeManager

import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.zapret.byedpi.R
import com.zapret.byedpi.core.LogEntry
import com.zapret.byedpi.core.LogLevel
import com.zapret.byedpi.databinding.ItemLogBinding

class LogLineAdapter : RecyclerView.Adapter<LogLineAdapter.Holder>() {

    private var items: List<LogEntry> = emptyList()
    private var query: String = ""

    fun submit(newItems: List<LogEntry>, searchQuery: String = "") {
        items = newItems
        query = searchQuery.trim()
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemLogBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return Holder(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(items[position])
    }

    inner class Holder(private val binding: ItemLogBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(entry: LogEntry) {
            val line = entry.toDisplayLine()
            val context = binding.root.context
            val color = when (entry.level) {
                LogLevel.ERROR -> R.attr.zpStateOff
                LogLevel.WARN -> R.attr.zpStateBusy
                LogLevel.INFO -> R.attr.zpLogText
                LogLevel.DEBUG -> R.attr.zpTextSecondary
            }
            val textColor = ThemeManager.resolveColor(context, color)
            binding.tvLogLine.setTextColor(textColor)
            binding.tvLogLine.text = if (query.isEmpty()) {
                line
            } else {
                highlight(line, query, context)
            }
        }

        private fun highlight(line: String, q: String, context: android.content.Context): CharSequence {
            val lowerLine = line.lowercase()
            val lowerQuery = q.lowercase()
            val spans = mutableListOf<Pair<Int, Int>>()
            var from = 0
            while (true) {
                val idx = lowerLine.indexOf(lowerQuery, from)
                if (idx < 0) break
                spans.add(idx to (idx + q.length))
                from = idx + q.length.coerceAtLeast(1)
            }
            if (spans.isEmpty()) return line
            val bg = ThemeManager.resolveColor(context, R.attr.zpBrandContainer)
            val fg = ThemeManager.resolveColor(context, R.attr.zpOnBrandContainer)
            val spannable = SpannableString(line)
            for ((start, end) in spans) {
                if (start < 0 || end > line.length || start >= end) continue
                spannable.setSpan(
                    BackgroundColorSpan(bg),
                    start,
                    end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                spannable.setSpan(
                    ForegroundColorSpan(fg),
                    start,
                    end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            return spannable
        }
    }
}
