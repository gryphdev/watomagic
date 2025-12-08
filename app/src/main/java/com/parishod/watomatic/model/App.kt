package com.parishod.watomagic.model

data class App(
        val name: String,
        val packageName: String,
        val isExperimental: Boolean = false
)