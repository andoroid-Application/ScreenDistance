package com.example.screendistance

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    private const val NAME = "settings"

    const val KEY_ENABLED = "enabled"
    const val KEY_THRESHOLD_CM = "threshold_cm"
    const val KEY_CALIB = "calib"
    const val KEY_MODE = "mode"
    const val KEY_HUD = "hud"

    const val MODE_CAMERA = "camera"
    const val MODE_PROXIMITY = "proximity"

    fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun enabled(ctx: Context) = prefs(ctx).getBoolean(KEY_ENABLED, false)
    fun thresholdCm(ctx: Context) = prefs(ctx).getFloat(KEY_THRESHOLD_CM, 30f)
    fun calib(ctx: Context) = prefs(ctx).getFloat(KEY_CALIB, 1.0f)
    fun mode(ctx: Context) = prefs(ctx).getString(KEY_MODE, MODE_CAMERA) ?: MODE_CAMERA
    fun hud(ctx: Context) = prefs(ctx).getBoolean(KEY_HUD, false)
}