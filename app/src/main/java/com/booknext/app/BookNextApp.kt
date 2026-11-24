package com.booknext.app

import android.app.Application
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class BookNextApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // PDFBox 要先加载字形表等资源，之后 PDF 目录、搜索、重排才能用
        PDFBoxResourceLoader.init(applicationContext)
    }
}
