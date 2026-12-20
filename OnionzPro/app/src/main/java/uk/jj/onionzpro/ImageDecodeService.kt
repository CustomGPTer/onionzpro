// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.SharedMemory
import android.system.OsConstants
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Decodes downloaded pictures in an isolated process with no app data, network or vault key.
 * Only the encoded bytes go in and only raw pixels come back.
 */
class ImageDecodeService : Service() {
    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != DECODE) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(DESCRIPTOR)
            val length = data.readInt()
            val input = SharedMemory.CREATOR.createFromParcel(data)
            val output = SharedMemory.CREATOR.createFromParcel(data)
            val size = runCatching { decode(input, length, output) }.getOrNull()
            input.close()
            output.close()
            reply?.writeInt(if (size == null) 0 else 1)
            reply?.writeInt(size?.first ?: 0)
            reply?.writeInt(size?.second ?: 0)
            return true
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private fun decode(input: SharedMemory, length: Int, output: SharedMemory): Pair<Int, Int> {
        require(length in 1..input.size)
        val bytes = ByteArray(length)
        val source = input.mapReadOnly()
        try { source.get(bytes) } finally { SharedMemory.unmap(source) }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth in 1..12000 && bounds.outHeight in 1..12000)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
        bytes.fill(0)
        if (bitmap.config != Bitmap.Config.ARGB_8888) {
            val converted = bitmap.copy(Bitmap.Config.ARGB_8888, false)
            bitmap.recycle()
            bitmap = requireNotNull(converted)
        }
        try {
            require(bitmap.byteCount <= output.size)
            val target = output.mapReadWrite()
            try { bitmap.copyPixelsToBuffer(target) } finally { SharedMemory.unmap(target) }
            return bitmap.width to bitmap.height
        } finally {
            bitmap.recycle()
        }
    }

    internal companion object {
        private const val DESCRIPTOR = "uk.jj.onionzpro.ImageDecodeService"
        private const val DECODE = IBinder.FIRST_CALL_TRANSACTION
        private const val MAX_SIDE = 2048
        private const val OUTPUT_BYTES = 2100 * 2100 * 4

        /** Blocking call for a worker thread. The isolated process is unbound after every picture. */
        fun decode(context: Context, data: ByteArray): Bitmap {
            check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper())
            val ready = CountDownLatch(1)
            var service: IBinder? = null
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    service = binder
                    ready.countDown()
                }
                override fun onServiceDisconnected(name: ComponentName?) { service = null }
                override fun onBindingDied(name: ComponentName?) { ready.countDown() }
                override fun onNullBinding(name: ComponentName?) { ready.countDown() }
            }
            val intent = Intent(context, ImageDecodeService::class.java)
            check(context.bindService(intent, Context.BIND_AUTO_CREATE, context.mainExecutor, connection))
            val input = SharedMemory.create("preview-in", data.size)
            val output = SharedMemory.create("preview-out", OUTPUT_BYTES)
            try {
                val write = input.mapReadWrite()
                try { write.put(data) } finally { SharedMemory.unmap(write) }
                check(input.setProtect(OsConstants.PROT_READ))
                check(ready.await(10, TimeUnit.SECONDS))
                val binder = checkNotNull(service)
                val request = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    request.writeInterfaceToken(DESCRIPTOR)
                    request.writeInt(data.size)
                    input.writeToParcel(request, 0)
                    output.writeToParcel(request, 0)
                    check(binder.transact(DECODE, request, reply, 0))
                    check(reply.readInt() == 1)
                    val width = reply.readInt()
                    val height = reply.readInt()
                    require(width in 1..MAX_SIDE + 52 && height in 1..MAX_SIDE + 52 &&
                        width.toLong() * height * 4 <= OUTPUT_BYTES)
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    val pixels: ByteBuffer = output.mapReadOnly()
                    try {
                        pixels.limit(width * height * 4)
                        bitmap.copyPixelsFromBuffer(pixels)
                    } finally {
                        SharedMemory.unmap(pixels)
                    }
                    return bitmap
                } finally {
                    request.recycle()
                    reply.recycle()
                }
            } finally {
                input.close()
                output.close()
                runCatching { context.unbindService(connection) }
            }
        }
    }
}
