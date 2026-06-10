package com.tbs.ticketbooking.config;

import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Mock RedissonClient that provides in-process distributed locking
 * using {@link ReentrantLock} — no Redis server required.
 *
 * Active when {@code tbs.redis.mock=true} (the default profile).
 * Switch to the real {@link RedisConfig} by activating the "prod" profile.
 */
@Configuration
@EnableCaching
@ConditionalOnProperty(name = "tbs.redis.mock", havingValue = "true", matchIfMissing = true)
public class MockRedisConfig {

    /** One ReentrantLock per lock-key, shared across threads in the same JVM. */
    private static final ConcurrentHashMap<String, ReentrantLock> LOCK_MAP = new ConcurrentHashMap<>();

    @Bean(destroyMethod = "")
    public RedissonClient redissonClient() {
        return (RedissonClient) Proxy.newProxyInstance(
                RedissonClient.class.getClassLoader(),
                new Class<?>[]{RedissonClient.class},
                new RedissonClientHandler());
    }

    // ── Handlers ────────────────────────────────────────────────────────────

    private static class RedissonClientHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("getLock".equals(name) && args != null && args.length == 1) {
                String key = (String) args[0];
                ReentrantLock lock = LOCK_MAP.computeIfAbsent(key, k -> new ReentrantLock(true));
                return createRLockProxy(lock);
            }
            if ("equals".equals(name) && args != null && args.length == 1) {
                return proxy == args[0];
            }
            if ("hashCode".equals(name)) {
                return System.identityHashCode(proxy);
            }
            if ("toString".equals(name)) {
                return "MockRedissonClient";
            }
            // shutdown() and other lifecycle calls — no-op
            if (method.getReturnType() == void.class) {
                return null;
            }
            return defaultValue(method.getReturnType());
        }
    }

    private static RLock createRLockProxy(ReentrantLock delegate) {
        return (RLock) Proxy.newProxyInstance(
                RLock.class.getClassLoader(),
                new Class<?>[]{RLock.class},
                new RLockHandler(delegate));
    }

    private static class RLockHandler implements InvocationHandler {
        private final ReentrantLock delegate;

        RLockHandler(ReentrantLock delegate) {
            this.delegate = delegate;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("equals".equals(name) && args != null && args.length == 1) {
                return proxy == args[0];
            }
            if ("hashCode".equals(name)) {
                return System.identityHashCode(proxy);
            }
            if ("toString".equals(name)) {
                return "MockRLock";
            }

            return switch (name) {
                case "tryLock" -> {
                    if (args == null || args.length == 0) {
                        yield delegate.tryLock();
                    }
                    // tryLock(waitTime, leaseTime, unit)
                    long waitTime = toLong(args[0]);
                    // leaseTime (args[1]) is ignored for ReentrantLock — it holds until unlock()
                    TimeUnit unit = (TimeUnit) args[2];
                    yield delegate.tryLock(waitTime, unit);
                }
                case "lock" -> {
                    delegate.lock();
                    yield null;
                }
                case "unlock" -> {
                    if (delegate.isHeldByCurrentThread()) {
                        delegate.unlock();
                    }
                    yield null;
                }
                case "isHeldByCurrentThread" -> delegate.isHeldByCurrentThread();
                case "isLocked"             -> delegate.isLocked();
                case "forceUnlock"          -> {
                    while (delegate.isHeldByCurrentThread()) delegate.unlock();
                    yield true;
                }
                // Return safe defaults for any other RLock methods
                default -> defaultValue(method.getReturnType());
            };
        }

        private static long toLong(Object o) {
            return o instanceof Number n ? n.longValue() : 0L;
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class || type == Boolean.class) return false;
        if (type == int.class     || type == Integer.class) return 0;
        if (type == long.class    || type == Long.class)    return 0L;
        return null;
    }
}
