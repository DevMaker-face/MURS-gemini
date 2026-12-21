package com.example.data

import android.content.Context
import androidx.datastore.preferences.preferencesDataStore

/**
 * Única instancia DataStore de MUR (archivo "mur_prefs").
 *
 * Compartida entre [MurLocalStore] y [com.example.capabilities.config.MurConfigStore]
 * para que toda la configuración del programa viva en una sola base de datos.
 * (Debe existir exactamente una instancia por archivo: no duplicar este delegate.)
 */
internal val Context.murDataStore by preferencesDataStore(name = "mur_prefs")
