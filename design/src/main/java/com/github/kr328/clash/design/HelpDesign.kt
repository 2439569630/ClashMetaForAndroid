package com.github.kr328.clash.design

import android.content.Context
import android.net.Uri
import android.view.View
import com.github.kr328.clash.design.databinding.DesignSettingsCommonBinding
import com.github.kr328.clash.design.preference.ClickablePreference
import com.github.kr328.clash.design.preference.category
import com.github.kr328.clash.design.preference.clickable
import com.github.kr328.clash.design.preference.preferenceScreen
import com.github.kr328.clash.design.preference.tips
import com.github.kr328.clash.design.util.applyFrom
import com.github.kr328.clash.design.util.bindAppBarElevation
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.root

class HelpDesign(
    context: Context,
    private val versionName: String,
    private val coreVersion: String,
    private val onCheckUpdate: () -> Unit,
    openLink: (Uri) -> Unit,
) : Design<Unit>(context) {
    private var updateItem: ClickablePreference? = null

    /** 由 Activity 在检查过程中改写，显示"正在检查…"或"有新版本" */
    fun setUpdateSummary(text: CharSequence) {
        updateItem?.summary = text
    }

    private val binding = DesignSettingsCommonBinding
        .inflate(context.layoutInflater, context.root, false)

    override val root: View
        get() = binding.root

    init {
        binding.surface = surface

        binding.activityBarLayout.applyFrom(context)

        binding.scrollRoot.bindAppBarElevation(binding.activityBarLayout)

        val screen = preferenceScreen(context) {
            // 关于信息集中在这一页：应用版本、内核版本、检查更新，
            // 再往下才是原有的帮助链接，不再单独做一个关于弹窗。
            tips(R.string.about_version_summary) {
                text = context.getString(R.string.about_version_summary, versionName, coreVersion)
            }

            category(R.string.update_category)

            updateItem = clickable(
                title = R.string.check_update,
                icon = R.drawable.ic_baseline_update,
            ) {
                summary = context.getString(R.string.update_current_version, versionName)
                clicked { onCheckUpdate() }
            }

            tips(R.string.tips_help)

            category(R.string.document)

            clickable(
                title = R.string.clash_wiki,
                summary = R.string.clash_wiki_url
            ) {
                clicked {
                    openLink(Uri.parse(context.getString(R.string.clash_wiki_url)))
                }
            }

            clickable(
                title = R.string.clash_meta_wiki,
                summary = R.string.clash_meta_wiki_url
            ) {
                clicked {
                    openLink(Uri.parse(context.getString(R.string.clash_meta_wiki_url)))
                }
            }

            category(R.string.sources)

            clickable(
                title = R.string.clash_meta_core,
                summary = R.string.clash_meta_core_url
            ) {
                clicked {
                    openLink(Uri.parse(context.getString(R.string.clash_meta_core_url)))
                }
            }

            clickable(
                title = R.string.clash_meta_for_android,
                summary = R.string.meta_github_url
            ) {
                clicked {
                    openLink(Uri.parse(context.getString(R.string.meta_github_url)))
                }
            }
        }

        binding.content.addView(screen.root)
    }
}