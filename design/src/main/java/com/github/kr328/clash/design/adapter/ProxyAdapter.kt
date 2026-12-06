package com.github.kr328.clash.design.adapter

import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.component.ProxyView
import com.github.kr328.clash.design.component.ProxyViewConfig
import com.github.kr328.clash.design.component.ProxyViewState

class ProxyAdapter(
    private val config: ProxyViewConfig,
    private val clicked: (String) -> Unit,
) : RecyclerView.Adapter<ProxyAdapter.Holder>() {
    class Holder(val view: ProxyView) : RecyclerView.ViewHolder(view)

    var selectable: Boolean = false
    var states: List<ProxyViewState> = emptyList()

    /**
     * 按节点名批量刷新延迟。
     *
     * 只改 [ProxyViewState.liveDelay]，不重建列表，因此滚动位置、当前选中项都不受影响。
     * 返回值表示是否有节点的延迟真的变了，调用方据此决定要不要重绘。
     */
    fun updateDelays(delays: Map<String, Int>): Boolean {
        var changed = false

        for (state in states) {
            if (state.proxy.isGroup) continue

            val incoming = delays[state.proxy.name] ?: continue

            if (state.liveDelay != incoming) {
                state.liveDelay = incoming
                changed = true
            }
        }

        return changed
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        return Holder(ProxyView(config.context, config))
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val current = states[position]

        holder.view.apply {
            state = current

            setOnClickListener {
                clicked(current.proxy.name)
            }

            val isSelector = selectable

            isFocusable = isSelector
            isClickable = isSelector

            current.update(true)
        }
    }

    override fun getItemCount(): Int {
        return states.size
    }
}
