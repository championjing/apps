// SPSC 无锁字节环形缓冲（单生产者 = AAudio 读线程，单消费者 = MovWriter 写线程）。
// 容量取 2 的幂；生产者写、消费者读，均非阻塞，返回实际字节数。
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

    // 生产者：写入 len 字节，返回实际写入（缓冲满时可能 < len）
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

    // 消费者：最多读 len 字节到 dst，返回实际读取（无数据时 0）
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
    std::atomic<size_t> head_{0};  // 生产者写指针
    std::atomic<size_t> tail_{0};  // 消费者读指针
};
