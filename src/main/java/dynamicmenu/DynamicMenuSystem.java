package dynamicmenu;

import dynamicmenu.DynamicMenuSystem.OrderResponse.OrderResponseBuilder;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;

public class DynamicMenuSystem {

    public class Ingredient {
        private final String name;
        private final AtomicLong quantity;

        public Ingredient(String name) {
            this(name, 0l);
        }

        public Ingredient(String name, long quantity) {
            if (name == null || name.isBlank())
                throw new IllegalArgumentException("dish Name must not be null or empty");

            if (quantity < 0)
                throw new IllegalArgumentException("Ingredient quantity must not be negative");

            this.name = name;
            this.quantity = new AtomicLong(quantity);
        }

        public void updateQuantityWithDelta(long delta) {
            this.quantity.addAndGet(delta);
        }

        public boolean isQuantityAvailable(long quantity) {
            return this.quantity.get() >= quantity;
        }

        public long getAvailable() {
            return this.quantity.get();
        }
    }

    public class Dish {
        private final String name;
        private final TreeMap<String, Long> ingredients;

        public Dish(String name, Map<String, Long> ingredients) {
            if (ingredients == null || ingredients.isEmpty())
                throw new IllegalArgumentException("Dish must contain ingredients");
            if (name == null || name.isBlank())
                throw new IllegalArgumentException("dish Name must not be null or empty");

            ingredients.forEach((ingredient, quantity) -> {
                if (ingredient == null || ingredient.isBlank()
                        || quantity == null || quantity <= 0) {
                    throw new IllegalArgumentException(
                            "Invalid ingredient or quantity");
                }
            });

            this.name = name;
            this.ingredients = new TreeMap<>(ingredients);
        }

        public TreeMap<String, Long> getIngredients() {
            return new TreeMap<>(ingredients);
        }

        public String getName() {
            return name;
        }
    }

    public interface IngredientLockingStrategy {
        List<String> readLock(List<String> ingredients);
        List<String> writeLock(List<String> ingredients);
        void readUnLock(List<String> ingredients);
        void writeUnLock(List<String> ingredients);
    }

    public class IngredientSingleLockStrategy implements IngredientLockingStrategy {
        private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();

        @Override
        public List<String> readLock(List<String> ingredients) {
            lock.readLock().lock();
            return ingredients;
        }

        @Override
        public List<String> writeLock(List<String> ingredients) {
            lock.writeLock().lock();
            return ingredients;
        }

        @Override
        public void readUnLock(List<String> ingredients) {
            lock.readLock().unlock();
        }

        @Override
        public void writeUnLock(List<String> ingredients) {
            lock.writeLock().unlock();
        }
    }

    public class IngredientMultiLockStrategy implements IngredientLockingStrategy {

        public final Map<String, ReentrantReadWriteLock> locks = new ConcurrentHashMap<>();

        @Override
        public List<String> readLock(List<String> ingredients) {
            return acquireLocks(ingredients, false);
        }

        @Override
        public List<String> writeLock(List<String> ingredients) {
            return acquireLocks(ingredients, true);
        }

        @Override
        public void readUnLock(List<String> ingredients) {
            unlock(ingredients, false);
        }

        @Override
        public void writeUnLock(List<String> ingredients) {
            unlock(ingredients, true);
        }

        private List<String> acquireLocks(List<String> ingredients, boolean write) {
            List<String> sortedIngredients = getSortedIngredients(ingredients);

            List<ReentrantReadWriteLock> acquiredLocks = new ArrayList<>(sortedIngredients.size());
            try {
                for (String ingredient : sortedIngredients) {
                    ReentrantReadWriteLock lock = locks.computeIfAbsent(ingredient, _ -> new ReentrantReadWriteLock());
                    if (write)
                        lock.writeLock().lock();
                    else
                        lock.readLock().lock();

                    acquiredLocks.add(lock);
                }

                return List.copyOf(sortedIngredients);

            } catch (RuntimeException | Error failure) {
                rollback(acquiredLocks, write, failure);
                throw failure;
            }
        }

        private void rollback(List<ReentrantReadWriteLock> acquiredLocks, boolean write, Throwable originalFailure) {
            for (int i = acquiredLocks.size() - 1; i >= 0; --i) {
                try {
                    ReentrantReadWriteLock lock = acquiredLocks.get(i);

                    if (write)
                        lock.writeLock().unlock();
                    else
                        lock.readLock().unlock();

                } catch (RuntimeException | Error rollbackFailure) {
                    originalFailure.addSuppressed(rollbackFailure);
                }
            }
        }

        private void unlock(List<String> orderedIngredients, boolean write) {
            orderedIngredients.reversed().forEach(ingredient -> {
                ReentrantReadWriteLock lock = locks.get(ingredient);
                if (lock == null)
                    throw new IllegalStateException(
                            "Missing lock for ingredient: " + ingredient);
                if (write)
                    lock.writeLock().unlock();
                else
                    lock.readLock().unlock();
            });
        }

        private List<String> getSortedIngredients(List<String> ingredients) {
            return ingredients.stream()
                    .distinct()
                    .sorted()
                    .toList();
        }
    }

    public class IngredientInventory {
        private final Map<String, DynamicMenuSystem.Ingredient> ingredients = new ConcurrentHashMap<>();
        private final DynamicMenuSystem.IngredientLockingStrategy lockingStrategy;

        public IngredientInventory(IngredientLockingStrategy lockingStrategy) {
            this.lockingStrategy = lockingStrategy;
        }

        public void updateIngredientQuantityWithDelta(String transactionId, String name, long delta) {
            transactionId = Optional.ofNullable(transactionId).orElse(UUID.randomUUID().toString());
            List<String> ingredients = Collections.singletonList(name);
            List<String> acquiredLocks = lockingStrategy.writeLock(ingredients);
            try {
                Ingredient ingredient = this.ingredients.computeIfAbsent(name, Ingredient::new);
                ingredient.updateQuantityWithDelta(delta);
            } finally {
                lockingStrategy.writeUnLock(acquiredLocks);
            }
        }

        public boolean isAvailableOrThrowException(String transactionId, Map<String, Long> ingredientsWithQuantity, long quantity) throws IngredientNotAvailableException {
            transactionId = Optional.ofNullable(transactionId).orElse(UUID.randomUUID().toString());
            List<String> ingredients = ingredientsWithQuantity.keySet().stream().toList();

            List<String> acquiredLocks = lockingStrategy.readLock(ingredients);
            try {
                for (Map.Entry<String, Long> entry : ingredientsWithQuantity.entrySet()) {
                    long requiredQuantity = Math.multiplyExact(entry.getValue(), quantity);
                    long availableQuantity = Optional.ofNullable(this.ingredients.get(entry.getKey()))
                            .map(Ingredient::getAvailable)
                            .orElse(0l);
                    if (availableQuantity < requiredQuantity)
                        throw new IngredientNotAvailableException(availableQuantity, requiredQuantity, entry.getKey());
                }
            } finally {
                lockingStrategy.readUnLock(acquiredLocks);
            }

            return true;
        }

        public void validateAndReduceAvailableIngredients(String transactionId, Map<String, Long> ingredientsWithQuantity, long quantity) throws IngredientNotAvailableException {
            transactionId = Optional.ofNullable(transactionId).orElse(UUID.randomUUID().toString());
            List<String> ingredients = ingredientsWithQuantity.keySet().stream().toList();

            isAvailableOrThrowException(transactionId, ingredientsWithQuantity, quantity);
            List<String> acquiredLocks = lockingStrategy.writeLock(ingredients);
            try {
                isAvailableOrThrowException(transactionId, ingredientsWithQuantity, quantity);
                for (Map.Entry<String, Long> entry : ingredientsWithQuantity.entrySet()) {
                    long requiredQuantity = Math.multiplyExact(entry.getValue(), quantity);
                    Ingredient ingredient = this.ingredients.get(entry.getKey());
                    ingredient.updateQuantityWithDelta(-requiredQuantity);
                }
            } finally {
                lockingStrategy.writeUnLock(acquiredLocks);
            }
        }
    }

    public class IngredientNotAvailableException extends Exception {
        private final long availableQuqntity, requiredQuntity;
        private final String name;

        public IngredientNotAvailableException(long availableQuantity, long requiredQuantity, String name) {
            this.availableQuqntity = availableQuantity;
            this.requiredQuntity = requiredQuantity;
            this.name = name;
            super(String.format("For %s required quantity is %s while available is %s", name, requiredQuantity, availableQuantity));
        }
    }

    public class Menu {
        private final Map<String, Dish> dishes = new ConcurrentHashMap<>();

        public void addDish(String name, Map<String, Long> ingredients) {
            if (dishes.putIfAbsent(name, new Dish(name, ingredients)) != null)
                throw new IllegalArgumentException(String.format("Dish %s already present.", name));
        }

        public Dish getDish(String name) {
            return Optional.ofNullable(this.dishes.get(name))
                    .orElseThrow(() -> new IllegalArgumentException(String.format("Dish %s was not found", name)));
        }

        public Collection<Dish> getDishes() {
            return dishes.values();
        }
    }

    public record OrderRequest(Map<String, Long> dishes) {
            public OrderRequest(Map<String, Long> dishes) {
                this.dishes = new LinkedHashMap<>(dishes);
            }

            @Override
            public Map<String, Long> dishes() {
                return new LinkedHashMap<>(dishes);
            }

            public static final class OrderRequestBuilder {
                private final Map<String, Long> dishes = new HashMap<>();

                public OrderRequestBuilder add(String dishName, long quantity) {
                    this.dishes.merge(dishName, quantity, Math::addExact);
                    return this;
                }

                public OrderRequest build() {
                    return new OrderRequest(dishes);
                }
            }
        }

    public static class OrderResponse {
        private final String orderId;
        private final Map<String, Long> dishes;

        public OrderResponse(String orderId, Map<String, Long> dishes) {
            this.orderId = orderId;
            this.dishes = Map.copyOf(dishes);
        }

        public static final class OrderResponseBuilder {
            private String orderId;
            private final Map<String, Long> dishes = new HashMap<>();

            public OrderResponseBuilder withOrderId(String orderId) {
                this.orderId = orderId;
                return this;
            }

            public OrderResponseBuilder withDish(String dish, Long quantity) {
                this.dishes.merge(dish, quantity, Math::addExact);
                return this;
            }

            public OrderResponse build() {
                return new OrderResponse(this.orderId, this.dishes);
            }
        }

        @Override
        public String toString() {
            return dishes.toString();
        }
    }

    public class Restaurant {

        private final Menu menu;
        private final IngredientInventory ingredientInventory;

        public Restaurant(Menu menu, IngredientInventory ingredientInventory) {
            this.menu = menu;
            this.ingredientInventory = ingredientInventory;
        }

        public void addIngredient(String name, long quantity) {
            if (quantity <= 0)
                throw new IllegalArgumentException(String.format("Quntity for ingredient %s is %s, must be greater than 0.", name, quantity));
            this.ingredientInventory.updateIngredientQuantityWithDelta(null, name, quantity);
        }

        public void addDish(String name, Map<String, Long> ingredients) {
            this.menu.addDish(name, ingredients);
        }

        public List<String> getDynamicMenu() {
            String transactionId = UUID.randomUUID().toString();
            return this.menu.getDishes()
                    .stream()
                    .filter(dish -> {
                        try {
                            return this.ingredientInventory.isAvailableOrThrowException(transactionId, dish.getIngredients(), 1);
                        } catch (IngredientNotAvailableException e) {
                            return false;
                        }
                    })
                    .map(Dish::getName)
                    .toList();
        }

        private void executeOrder(String transactionId, String dishName, long quantity) throws IngredientNotAvailableException {
            Dish dish = menu.getDish(dishName);
            this.ingredientInventory.validateAndReduceAvailableIngredients(transactionId, dish.getIngredients(), quantity);
        }

        public OrderResponse createOrder(OrderRequest orderRequest) {
            String orderId = UUID.randomUUID().toString();
            OrderResponseBuilder orderResponseBuilder = new OrderResponseBuilder();
            orderResponseBuilder.withOrderId(orderId);

            for (Map.Entry<String, Long> entry : orderRequest.dishes().entrySet()) {
                try {
                    if (entry.getValue() <= 0)
                        throw new IllegalArgumentException(String.format("Order quantity for dish %s must be greater than equal to 0", entry.getKey()));
                    for (long i = 0; i < entry.getValue(); ++i) {
                        executeOrder(orderId, entry.getKey(), 1l);
                        orderResponseBuilder.withDish(entry.getKey(), 1l);
                    }
                } catch (Exception exception) {
                    System.out.println(exception.getMessage());
                }
            }

            return orderResponseBuilder.build();
        }
    }

    public class RestaurantFactory {

        public Restaurant generate(IngredientLockingStrategy IngredientLockingStrategy) {
            return new Restaurant(new Menu(), new IngredientInventory(IngredientLockingStrategy));
        }
    }

    void main() throws InterruptedException {
        Restaurant restaurant = new RestaurantFactory().generate(new IngredientSingleLockStrategy());

        restaurant.addIngredient("IngA", 4);
        restaurant.addDish("DishA", new HashMap<>() {{
            put("IngA", 1L);
        }});
        restaurant.addDish("DishB", new HashMap<>() {{
            put("IngA", 1L);
            put("IngB", 2L);
        }});
        System.out.println(restaurant.getDynamicMenu());
        restaurant.addIngredient("IngB", 2);
        System.out.println(restaurant.getDynamicMenu());

        OrderRequest orderRequestA = new OrderRequest(new HashMap<>() {{
            put("DishA", 1L);
            put("DishB", 2L);
        }});
        OrderRequest orderRequestB = new OrderRequest(new HashMap<>() {{
            put("DishB", 2L);
            put("DishA", 2L);
        }});
        Thread a = new Thread(() -> System.out.println(restaurant.createOrder(orderRequestA)));
        Thread b = new Thread(() -> System.out.println(restaurant.createOrder(orderRequestB)));

        a.start();
        b.start();

        a.join();
        b.join();

        System.out.println(restaurant.getDynamicMenu());
    }

}
