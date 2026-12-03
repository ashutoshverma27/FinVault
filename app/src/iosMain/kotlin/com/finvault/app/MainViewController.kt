package com.finvault.app

import androidx.compose.ui.window.ComposeUIViewController

/** Called from the iOS app (Swift): `MainViewControllerKt.MainViewController()`. */
fun MainViewController() = ComposeUIViewController { App() }
