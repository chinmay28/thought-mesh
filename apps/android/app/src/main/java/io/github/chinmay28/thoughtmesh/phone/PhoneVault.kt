package io.github.chinmay28.thoughtmesh.phone

import android.content.Context
import io.github.chinmay28.thoughtmesh.core.PhoneData
import io.github.chinmay28.thoughtmesh.core.mesh.FileVault
import io.github.chinmay28.thoughtmesh.core.mesh.Mesh
import io.github.chinmay28.thoughtmesh.core.mesh.Notes
import io.github.chinmay28.thoughtmesh.core.sync.CloudSync
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * The phone's Thought Mesh: the vault in the app's private files and the
 * domain over it, all from :core — the screens only draw what this answers.
 * One per process, so the link index's parse cache is shared by every screen
 * and the share sheet.
 *
 * [revision] moves whenever something here wrote to the vault (a save, a
 * rename, a sync, an import), which is how open screens know to reload. A
 * change made behind the app's back needs nothing: every read is a fresh
 * snapshot of the files.
 */
class PhoneVault private constructor(dataDir: File) {
    val data = PhoneData(dataDir)
    val vault = FileVault(data.vault)
    val mesh = Mesh(vault)
    val notes = Notes(mesh)
    val sync = CloudSync(vault, data.cloudSettings)

    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision

    fun changed() {
        _revision.value = _revision.value + 1
    }

    companion object {
        @Volatile
        private var instance: PhoneVault? = null

        fun get(context: Context): PhoneVault = instance ?: synchronized(this) {
            instance ?: PhoneVault(File(context.applicationContext.filesDir, "thoughtmesh")).also { instance = it }
        }
    }
}
