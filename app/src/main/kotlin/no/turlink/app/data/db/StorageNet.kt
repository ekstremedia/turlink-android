package no.turlink.app.data.db

import android.database.SQLException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.plus
import java.io.IOException

/**
 * The last net under a scope that uses the device's storage: a write that is refused (the storage is full), or a read of a database
 * that cannot be opened, ends its own job and never the app. What a press has to say about it is caught where the press is; here
 * nothing is told. Any other failure is a fault of the app's own and ends it as before, so that it is seen.
 */
fun storageNet() =
    CoroutineExceptionHandler { _, error ->
        if (error !is SQLException && error !is IOException) throw error
    }

/**
 * The model's own scope with [storageNet]. A model keeps it as a `viewModelScope` of its own, which hides the one without, so that no
 * job of it can be started outside the net.
 */
fun ViewModel.nettedScope(): CoroutineScope = viewModelScope + storageNet()
