package com.mja.reyamf.manager.ui.main

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.mja.reyamf.BuildConfig
import com.mja.reyamf.R
import com.mja.reyamf.common.getAttr
import com.mja.reyamf.common.gson
import com.mja.reyamf.common.model.Config
import com.mja.reyamf.common.runMain
import com.mja.reyamf.databinding.ActivityMainBinding
import com.mja.reyamf.manager.applist.AppListWindow
import com.mja.reyamf.manager.services.YAMFManagerProxy
import com.mja.reyamf.manager.sidebar.Action
import com.mja.reyamf.manager.sidebar.SidebarMenuService
import com.mja.reyamf.manager.sidebar.SidebarService
import com.mja.reyamf.manager.ui.setting.SettingActivity
import com.mja.reyamf.manager.utils.TipUtil
import com.mja.reyamf.xposed.IOpenCountListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private var _binding: ActivityMainBinding? = null
    private val binding get() = _binding
    var config: Config = Config()
    private val CODE_DRAW_OVER_OTHER_APP_PERMISSION = 2084

    companion object {
        const val TAG = "reYAMF_MainActivity"
    }

    private val openCountListener = object : IOpenCountListener.Stub() {
        override fun onUpdate(count: Int) {
            runMain {
                binding?.tvOpenCount?.text = count.toString()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        _binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding?.root)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }
        val typedValue = TypedValue()
        this@MainActivity.theme.resolveAttribute(android.R.attr.textColor, typedValue, true)
        binding?.toolbar?.overflowIcon?.setTint(typedValue.data)

        setSupportActionBar(binding?.toolbar)
        supportActionBar?.setDisplayShowTitleEnabled(false)

        YAMFManagerProxy.registerOpenCountListener(openCountListener)
        initUi()

        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivityForResult(intent, CODE_DRAW_OVER_OTHER_APP_PERMISSION)
        } else {}
    }

    private fun initUi() {
        config = runCatching { gson.fromJson(YAMFManagerProxy.configJson, Config::class.java) }
            .onFailure { Log.w(TAG, "cannot read the module config", it) }
            .getOrNull() ?: Config()
        val buildTime = YAMFManagerProxy.buildTime
        when(buildTime) {
            0L -> {
                binding?.apply {
                    ivIcon.setImageResource(R.drawable.ic_error_outline_24)
                    tvActive.setText(R.string.not_activated)
                    tvVersion.visibility = View.GONE
                    val colorError = theme.getAttr(androidx.appcompat.R.attr.colorError).data
                    val colorOnError = theme.getAttr(com.google.android.material.R.attr.colorOnError).data
                    mcvStatus.setCardBackgroundColor(colorError)
                    mcvStatus.outlineAmbientShadowColor = colorError
                    mcvStatus.outlineSpotShadowColor = colorError
                    tvActive.setTextColor(colorOnError)
                    tvVersion.setTextColor(colorOnError)
                    mcvInfo.visibility = View.GONE
                    mcvSideBar.visibility = View.GONE
                }
            }
            BuildConfig.BUILD_TIME -> {
                binding?.apply {
                    ivIcon.setImageResource(R.drawable.ic_round_check_circle_24)
                    tvActive.setText(R.string.activated)
                    tvVersion.text = buildString {
                        append(YAMFManagerProxy.versionName)
                        append(" (${YAMFManagerProxy.versionCode})")
                    }
                }
            }
            else -> {
                binding?.apply {
                    ivIcon.setImageResource(R.drawable.ic_warning_amber_24)
                    tvActive.setText(R.string.need_reboot)
                    tvVersion.text = buildString {
                        append("system: ${YAMFManagerProxy.versionName} (${YAMFManagerProxy.versionCode})\n")
                        append("module: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    }
                    mcvStatus.setCardBackgroundColor(MaterialColors.harmonizeWithPrimary(this@MainActivity, getColor(R.color.color_warning)))
                    mcvStatus.setOnClickListener {
                        MaterialAlertDialogBuilder(this@MainActivity)
                            .setTitle(R.string.need_reboot)
                            .setMessage(R.string.need_reboot_message)
                            .setPositiveButton(R.string.reboot) { _, _->
                                TipUtil.showTip(this@MainActivity, "do it yourself")
                            }
                            .show()
                    }
                    sliderTransparency.value = config.sidebarTransparency.toFloat()
                    tvTransparencyValue.text = "${config.sidebarTransparency}"
                }
            }
        }

        if (Build.VERSION.PREVIEW_SDK_INT != 0) {
            binding?.systemVersion?.text = buildString {
                append(Build.VERSION.CODENAME)
                append("Preview (API ${Build.VERSION.SDK_INT})")
            }
        } else {
            binding?.systemVersion?.text = buildString {
                append(Build.VERSION.RELEASE)
                append("(API ${Build.VERSION.SDK_INT})")
            }
        }
        binding?.tvBuildType?.text = BuildConfig.BUILD_TYPE

        binding?.apply {
            btLaunchSideBar.setOnClickListener {
                launchSidebar(Action.START.name)
            }

            msSideBar.isChecked = config.launchSideBarAtBoot
            msSideBar.setOnCheckedChangeListener { _, isChecked ->
                config.launchSideBarAtBoot = isChecked
                YAMFManagerProxy.updateConfig(gson.toJson(config))
            }

            msSideBarPosition.isChecked = config.sidebarPosition
            msSideBarPosition.setOnCheckedChangeListener { _, isChecked ->
                config.sidebarPosition = isChecked
                YAMFManagerProxy.updateConfig(gson.toJson(config))
                CoroutineScope(Dispatchers.IO).launch {
                    launchSidebar(Action.STOP.name)
                    delay(1000)
                    launchSidebar(Action.START.name)
                }
            }

            if (config.enableSidebar) {
                innerClSidebar.visibility = View.VISIBLE
            } else {
                innerClSidebar.visibility = View.GONE
            }

            msEnableSideBar.isChecked = config.enableSidebar

            msEnableSideBar.setOnCheckedChangeListener { _, isChecked ->
                if (isChecked) {
                    innerClSidebar.visibility = View.VISIBLE
                } else {
                    innerClSidebar.visibility = View.GONE
                    // Turning it off only hid the settings: the running sidebar stayed on screen.
                    launchSidebar(Action.STOP.name)
                }

                config.enableSidebar = isChecked
                YAMFManagerProxy.updateConfig(gson.toJson(config))
            }

            sliderTransparency.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) {}

                override fun onStopTrackingTouch(slider: Slider) {
                    tvTransparencyValue.text = "${slider.value.toInt()}"
                    config.sidebarTransparency = slider.value.toInt()
                    YAMFManagerProxy.updateConfig(gson.toJson(config))
                    launchSidebar(Action.STOP.name)

                    Handler(Looper.getMainLooper()).postDelayed({
                        try {
                            launchSidebar(Action.START.name)
                        } catch (e: Exception) {
                        }
                    }, 500)
                }
            })
        }
    }

    /** Starts or stops the sidebar. The action used to be ignored, so "stop" started it again. */
    private fun launchSidebar(action: String) {
        when (action) {
            Action.STOP.name -> {
                stopService(Intent(this, SidebarService::class.java))
                stopService(Intent(this, SidebarMenuService::class.java))
            }
            else -> {
                if (!config.enableSidebar) return
                startServiceSafely(Intent(this, SidebarService::class.java))
            }
        }
    }

    /** A background service start can be refused; the manager UI must not crash over it. */
    private fun startServiceSafely(intent: Intent) {
        runCatching { startService(intent) }
            .onFailure { Log.e(TAG, "cannot start ${intent.component?.className}", it) }
    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when(item.itemId) {
            R.id.new_window -> {
                YAMFManagerProxy.createWindow()
                true
            }
            R.id.channel -> {
                startActivity(Intent(Intent.ACTION_VIEW).apply {
                    data = "https://t.me/+HjGegWE9jBM0N2Rl".toUri()
                })
                true
            }
            R.id.open_app_list -> {
                startServiceSafely(Intent(this, AppListWindow::class.java))
                true
            }
            R.id.settings -> {
                startActivity(Intent(this, SettingActivity::class.java))
                true
            }
            R.id.github -> {
                startActivity(Intent(Intent.ACTION_VIEW).apply {
                    data = "https://github.com/JuanArton/reYAMF".toUri()
                })
                true
            }
            R.id.donate -> {
                startActivity(Intent(Intent.ACTION_VIEW).apply {
                    data = "https://linktr.ee/jxuanlie".toUri()
                })
                true
            }
            R.id.donate2 -> {
                startActivity(Intent(Intent.ACTION_VIEW).apply {
                    data = "https://duzhaokun123.github.io/donate.html".toUri()
                })
                true
            }
            R.id.current_to_window -> {
                YAMFManagerProxy.currentToWindow()
                true
            }
            else -> false
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == CODE_DRAW_OVER_OTHER_APP_PERMISSION) {
            if (resultCode == RESULT_OK) {
                //startService(Intent(this, SidebarUserSpace::class.java))
            } else {
                Toast.makeText(
                    this,
                    "Draw over other app permission not available. Closing the application",
                    Toast.LENGTH_SHORT
                ).show()

                finish()
            }
        } else {
            super.onActivityResult(requestCode, resultCode, data)
        }
    }

    override fun onDestroy() {
        runCatching { YAMFManagerProxy.unregisterOpenCountListener(openCountListener) }
        _binding = null
        super.onDestroy()
    }
}