package com.giovannimartins.rreader.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/** Remembers, in the settings file, that the app asked once to show notifications (ADR 0025). */
@Singleton
class NotificationPromptStore
    @Inject
    constructor(
        private val dataStore: DataStore<Preferences>,
    ) {
        /** Whether the app already asked; it never asks again, whatever the answer. */
        suspend fun asked(): Boolean = dataStore.data.first()[ASKED] == true

        suspend fun markAsked() {
            dataStore.edit { it[ASKED] = true }
        }

        private companion object {
            val ASKED = booleanPreferencesKey("notifications_asked")
        }
    }
