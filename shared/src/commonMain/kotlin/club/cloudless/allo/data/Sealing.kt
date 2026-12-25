package club.cloudless.allo.data

import club.cloudless.allo.core.SealedBackup

/** The cipher and key derivation [SealedBackup] runs on, which only a platform has (#339). */
expect fun sealingPrimitives(): SealedBackup.Primitives
