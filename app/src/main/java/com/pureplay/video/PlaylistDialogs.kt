package com.pureplay.video

import android.content.Context
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder

object PlaylistDialogs {

    fun showCreatePlaylistDialog(context: Context, onCreated: (UserPlaylist) -> Unit) {
        val input = EditText(context).apply {
            hint = context.getString(R.string.playlist_name_hint)
            setSingleLine(true)
        }
        val container = FrameLayout(context).apply {
            val pad = (20 * context.resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.create_playlist_title)
            .setView(container)
            .setPositiveButton(R.string.create) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) {
                    Toast.makeText(context, R.string.please_enter_playlist_name, Toast.LENGTH_SHORT).show()
                } else {
                    val created = PlaylistRepository.createPlaylist(context, name)
                    onCreated(created)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    fun showRenamePlaylistDialog(context: Context, playlist: UserPlaylist, onRenamed: () -> Unit) {
        val input = EditText(context).apply {
            hint = context.getString(R.string.playlist_name_hint)
            setSingleLine(true)
            setText(playlist.name)
            setSelection(text.length)
        }
        val container = FrameLayout(context).apply {
            val pad = (20 * context.resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.rename_playlist)
            .setView(container)
            .setPositiveButton(R.string.save) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) {
                    Toast.makeText(context, R.string.please_enter_playlist_name, Toast.LENGTH_SHORT).show()
                } else {
                    PlaylistRepository.renamePlaylist(context, playlist.id, name)
                    onRenamed()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    fun showAddToPlaylistDialog(context: Context, track: AudioTrack) {
        val playlists = PlaylistRepository.getAllPlaylists(context)
        if (playlists.isEmpty()) {
            showCreatePlaylistDialog(context) { created ->
                PlaylistRepository.addTrack(context, created.id, track)
                Toast.makeText(
                    context,
                    context.getString(R.string.added_to_playlist, created.name),
                    Toast.LENGTH_SHORT
                ).show()
            }
            return
        }

        val names = playlists.map { "${it.name} (${it.tracks.size})" } +
            context.getString(R.string.new_playlist_option)
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.add_to_playlist)
            .setItems(names.toTypedArray()) { _, which ->
                if (which == playlists.size) {
                    showCreatePlaylistDialog(context) { created ->
                        PlaylistRepository.addTrack(context, created.id, track)
                        Toast.makeText(
                            context,
                            context.getString(R.string.added_to_playlist, created.name),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                } else {
                    val target = playlists[which]
                    val added = PlaylistRepository.addTrack(context, target.id, track)
                    val msg = if (added) {
                        context.getString(R.string.added_to_playlist, target.name)
                    } else {
                        context.getString(R.string.already_in_playlist, target.name)
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }
}
