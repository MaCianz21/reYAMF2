package com.mja.reyamf.manager.adapter

import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.mja.reyamf.R
import com.mja.reyamf.common.model.AppInfo
import com.mja.reyamf.databinding.ItemAppBinding
import com.mja.reyamf.xposed.utils.componentName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppListAdapter (
    private val onClick: (AppInfo) -> Unit,
    private val appList: ArrayList<AppInfo>,
    private val onLongClick: (AppInfo) -> Unit,
    private val scope: CoroutineScope
) : RecyclerView.Adapter<AppListAdapter.ViewHolder>() {

    /**
     * Icons and labels resolved so far. Binding used to ask PackageManager again for every row it
     * showed, so scrolling re-resolved apps it had already resolved and each recycled row stayed
     * blank until its own load arrived.
     */
    private val iconCache = LruCache<String, Pair<Drawable, CharSequence>>(64)

    fun setData(items: List<AppInfo>?) {
        appList.apply {
            clear()
            items?.let { addAll(it) }
        }
    }
    override fun onCreateViewHolder(
        parent: ViewGroup,
        viewType: Int
    ): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false)
        return ViewHolder(view)
    }
    override fun onBindViewHolder(holder: ViewHolder, position: Int) = holder.bind(appList[position])

    override fun getItemCount(): Int = appList.size

    private fun cacheKey(appInfo: AppInfo): String =
        "${appInfo.activityInfo.componentName.flattenToString()}@${appInfo.userId}"

    inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val binding = ItemAppBinding.bind(itemView)
        private var currentAppInfo: AppInfo? = null

        fun bind(appInfo: AppInfo) {
            currentAppInfo = appInfo

            binding.ll.setOnClickListener {
                onClick(appInfo)
            }

            binding.ll.setOnLongClickListener {
                onLongClick(appInfo)
                true
            }

            val key = cacheKey(appInfo)
            val cached = iconCache.get(key)
            if (cached != null) {
                binding.ivIcon.setImageDrawable(cached.first)
                binding.tvLabel.text = cached.second
                return
            }

            binding.tvLabel.text = ""
            binding.ivIcon.setImageDrawable(null)

            // The window's own scope: closing the window cancels these loads with it, instead of
            // leaving one orphaned scope per bind behind.
            scope.launch {
                val context = binding.root.context
                val pm = context.packageManager
                val icon = try {
                    pm.getActivityIcon(appInfo.activityInfo.componentName)
                } catch (e: PackageManager.NameNotFoundException) {
                    ContextCompat.getDrawable(context, R.drawable.work_icon)
                }

                val label = appInfo.activityInfo.loadLabel(pm)
                if (icon != null) iconCache.put(key, icon to label)

                withContext(Dispatchers.Main) {
                    if (currentAppInfo == appInfo) {
                        binding.ivIcon.setImageDrawable(icon)
                        binding.tvLabel.text = label
                    }
                }
            }
        }
    }
}