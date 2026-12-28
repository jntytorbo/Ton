package com.example.data.util

import com.example.data.local.entity.ActorEntity
import com.example.data.local.entity.StudioEntity
import com.example.network.SexMexScraper

object DirectoryFilterPolicy {
    fun isManuallyAddedActor(actor: ActorEntity): Boolean {
        if (!actor.stashDbId.isNullOrBlank()) return false
        val trimmedName = actor.name.trim()
        if (trimmedName.endsWith(SexMexScraper.SEXMEX_CATALOG_NAME_SUFFIX, ignoreCase = true)) {
            return false
        }
        return true
    }

    fun isManuallyAddedStudio(studio: StudioEntity): Boolean {
        if (!studio.stashDbId.isNullOrBlank()) return false
        val trimmedName = studio.name.trim()
        if (trimmedName.equals("SexMex", ignoreCase = true)) return false
        return true
    }
}
