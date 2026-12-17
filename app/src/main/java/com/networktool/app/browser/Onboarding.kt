package com.networktool.app.browser

import com.networktool.app.R

import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** 新手引导弹窗：主界面首次启动自动弹；设置页也能手动打开（弹在当前 Activity 上，才看得见） */
object Onboarding {

    fun show(activity: AppCompatActivity, onDone: () -> Unit = {}) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.db_onboard_title)
            .setMessage(R.string.db_onboard_message)
            .setPositiveButton(R.string.db_onboard_ok) { _, _ -> onDone() }
            .setOnCancelListener { onDone() }
            .show()
    }
}
