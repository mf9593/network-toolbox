package com.networktool.app.browser

/**
 * 无痕窗口。
 *
 * 只是一个「独立的 Activity 子类」，代码完全复用 [MainActivity]：
 * 真正让它变成独立窗口的是 Manifest 里的 `taskAffinity` + `launchMode="singleTask"`，
 * 这样它和普通窗口是两个任务、两个实例，互不影响（普通窗口的标签不会被顶掉）。
 *
 * 无痕行为由 [MainActivity] 里的 `incognito` 逻辑负责：标签 WebView 构造时就关掉
 * DOM 存储 / 数据库 / 表单 / 缓存，不写历史，退出时清掉本次 Cookie 与缓存并恢复普通窗口的登录态。
 * 标记来自 Intent 里的 [MainActivity.EXTRA_INCOGNITO]。
 */
class IncognitoActivity : MainActivity()
