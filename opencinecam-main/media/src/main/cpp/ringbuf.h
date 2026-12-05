// SPDX-License-Identifier: Apache-2.0 */
// Copyright 2026 OpenCineCam contributors */

// SPSC lock-free byte ring (one producer = the native AAudio read thread, one consumer =
// the feeder's read through the JNI surface), ported from xiaomi15U-V where it carried the
// verified 48 kHz/24-bit capture (docs/plans/2026-11-30-audio-pipeline-migration.md).
// The capacity is a power of two; both sides are non-blocking and return the bytes moved.
#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <vector>

class RingBuffer {
public:
    explicit RingBuffer(size_t minCapacity) {
        size_t cap = 1;
        while (cap < minCapacity) cap <<= 1;
        buf_.resize(cap);
        mask_ = cap - 1;
    }

    // Producer: writes len bytes, returning what fit (less when the ring is full).
    size_t write(const uint8_t* data, size_t len) {
        size_t head = head_.load(std::memory_order_relaxed);
        size_t tail = tail_.load(std::memory_order_acquire);
        size_t avail = capacity() - (head - tail);
        size_t n = len < avail ? len : avail;
        if (n == 0) return 0;
        size_t pos = head & mask_;
        size_t first = capacity() - pos;
        if (n <= first) {
            std::memcpy(buf_.data() + pos, data, n);
        } else {
            std::memcpy(buf_.data() + pos, data, first);
            std::memcpy(buf_.data(), data + first, n - first);
        }
        head_.store(head + n, std::memory_order_release);
        return n;
    }

    // Consumer: reads up to len bytes into dst, returning what was there (0 when empty).
    size_t read(uint8_t* dst, size_t len) {
        size_t tail = tail_.load(std::memory_order_relaxed);
        size_t head = head_.load(std::memory_order_acquire);
        size_t avail = head - tail;
        size_t n = len < avail ? len : avail;
        if (n == 0) return 0;
        size_t pos = tail & mask_;
        size_t first = capacity() - pos;
        if (n <= first) {
            std::memcpy(dst, buf_.data() + pos, n);
        } else {
            std::memcpy(dst, buf_.data() + pos, first);
            std::memcpy(dst + first, buf_.data(), n - first);
        }
        tail_.store(tail + n, std::memory_order_release);
        return n;
    }

    size_t available() const {
        size_t head = head_.load(std::memory_order_acquire);
        size_t tail = tail_.load(std::memory_order_acquire);
        return head - tail;
    }

    size_t capacity() const { return buf_.size(); }

    void reset() {
        head_.store(0, std::memory_order_release);
        tail_.store(0, std::memory_order_release);
    }

private:
    std::vector<uint8_t> buf_;
    size_t mask_;
    std::atomic<size_t> head_{0};  // producer write cursor
    std::atomic<size_t> tail_{0};  // consumer read cursor
};
