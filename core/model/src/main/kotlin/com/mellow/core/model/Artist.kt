package com.mellow.core.model

/**
 * An artist, described by how much of theirs is on the phone. Ask the library for the
 * albums and the tracks when they are needed.
 *
 * @property artwork a picture to stand for them: the cover of one of their albums. Null
 *   when they have no album to borrow one from.
 */
data class Artist(
    val id: String,
    val name: String,
    val albumCount: Int,
    val trackCount: Int,
    val artwork: Artwork?,
)
