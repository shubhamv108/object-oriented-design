package featureflag;

import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;

public class FeatureFlagSystem {

    public class FeatureFlag {
        private String key;
        private List<Rule> rules;
        private String description;
        private boolean enabled;
        private int version;
        private Object defaultValue;

        public String getKey() {
            return key;
        }

        public void enable() {
            this.enabled = true;
        }

        public void disable() {
            this.enabled = true;
        }
    }

    public interface Rule {
        boolean evaluate(Map<String, Object> context);
    }

    public enum Operation {
        LT, LTE, GT, GTE, EQ, EQ_IGNORE_CASE, IS_NULL, IS_NOT_NULL, IS_VALID_EPOCH_IN_MILLIS
    }

    protected static class ConditionRule implements Rule {
        private final String key;
        private final Operation operation;
        private final Object value;
        private final Class<?> dataType;

        protected ConditionRule(String key, Operation operation, Object value, Class<?> dataType) {
            if (key == null || key.isEmpty() || operation == null)
                throw new IllegalArgumentException();
            this.key = key;
            this.operation = operation;
            this.value = value;
            this.dataType = dataType;
        }

        public boolean evaluate(Map<String, Object> m) {
            Object val = m.get(key);
            if (Operation.IS_NULL.equals(operation))
                return val == null;
            if (val == null)
                return false;

            if (this.dataType != null && !this.dataType.isInstance(val))
                return false;

            return switch (operation) {
                case LT -> compare(val, value) < 0;
                case LTE -> compare(val, value) <= 0;
                case GT -> compare(val, value) > 0;
                case GTE -> compare(val, value) >= 0;
                case EQ -> compare(val, value) == 0;
                case EQ_IGNORE_CASE -> val instanceof String && value instanceof String
                        && ((String) val).equalsIgnoreCase((String) value);
                case IS_NULL -> val == null;
                case IS_NOT_NULL -> val != null;
                case IS_VALID_EPOCH_IN_MILLIS -> isValidEpochMillis(val);
            };
        }

        private int compare(Object val, Object target) {
            if (val instanceof Number && target instanceof Number)
                return Double.compare(((Number) val).doubleValue(), ((Number) target).doubleValue());

            if (val instanceof String && target instanceof String)
                return ((String) val).compareTo((String) target);

            throw new IllegalArgumentException();
        }

        public static boolean isValidEpochMillis(Object timestamp) {
            if (!(timestamp instanceof Number))
                return false;
            try {
                Instant value = Instant.ofEpochMilli((Long) timestamp);
                return value.isBefore(Instant.now());
            } catch (DateTimeException e) {
                return false;
            }
        }
    }

    public abstract static class CompositeRule implements Rule {
        protected final List<Rule> rules = new ArrayList<>();
        public void add(Rule rule) {
            rules.add(rule);
        }
    }

    public static class AndRule extends CompositeRule {
        public boolean evaluate(Map<String, Object> m) {
            return rules.stream().allMatch(r -> r.evaluate(m));
        }
    }

    public static class OrRule extends CompositeRule {
        public boolean evaluate(Map<String, Object> m) {
            return rules.stream().anyMatch(r -> r.evaluate(m));
        }
    }

    public static class NotRule extends CompositeRule {
        public boolean evaluate(Map<String, Object> m) {
            return rules.stream().noneMatch(r -> r.evaluate(m));
        }
    }

    public enum RuleType {
        CONDITION, AND, OR, NOT
    }

    public class FeatureFlagCache {
        private final AtomicReference<Map<String, FeatureFlag>> flags = new AtomicReference<>(Map.of());

        public FeatureFlag get(String key) {
            return flags.get().get(key);
        }

        public Map<String, FeatureFlag> getAll() {
            return flags.get();
        }

        public void refresh(List<FeatureFlag> updatedFlags) {
            Map<String, FeatureFlag> snapshot =
                    updatedFlags.stream()
                            .collect(Collectors.toUnmodifiableMap(
                                    FeatureFlag::getKey,
                                    Function.identity()));

            flags.set(snapshot);
        }
    }

    public class FeatureFlagServie {
        private final AtomicReference<Map<String, FeatureFlag>> flags = new AtomicReference<>(Map.of());

        public void createFlag(FeatureFlag flag) {
            if (flags.get().putIfAbsent(flag.getKey(), flag) != null)
                throw new IllegalArgumentException("Feature flag already exists");
        }


        public FeatureFlag get(String key) {
            return Optional.ofNullable(flags.get().get(key))
                    .orElseThrow(() -> new NoSuchElementException("Feature flag not found"));
        }

        public Map<String, FeatureFlag> getAll() {
            return flags.get();
        }

        public void refresh(List<FeatureFlag> updatedFlags) {
            Map<String, FeatureFlag> snapshot = updatedFlags.stream()
                    .collect(Collectors.toUnmodifiableMap(
                            FeatureFlag::getKey,
                            Function.identity()));
            flags.set(snapshot);
        }
    }

}
