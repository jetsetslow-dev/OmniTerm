package com.jetsetslow.omniterm.data

/** The app's saved data, its secrets encrypted with this phone's Keystore key. */
fun AppRepository(db: AppDatabase): AppRepository = AppRepository(db, SecretStore)
