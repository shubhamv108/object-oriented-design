package dynamicmenu;

import dynamicmenu.DynamicMenuSystem.OrderResponse.OrderResponseBuilder;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
        List<String> readLock(String owner, List<String> ingredients);
        List<String> writeLock(String owner, List<String> ingredients);
        void readUnLock(String owner, List<String> ingredients);
        void writeUnLock(String owner, List<String> ingredients);
    }

    public class IngredientLock {
        private String writeLockOwner;
        private final Set<String> readLockOwners = ConcurrentHashMap.newKeySet();
        private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();

        public void readLock(String owner) {
            lock.readLock().lock();
            this.readLockOwners.add(owner);
        }

        public void writeLock(String owner) {
            lock.writeLock().lock();
            this.writeLockOwner = owner;
        }

        public void readUnLock(String owner) {
            if (this.readLockOwners.contains(owner)) {
                this.readLockOwners.remove(owner);
                lock.readLock().unlock();
            }
        }

        public void writeUnLock(String owner) {
            if (owner.equalsIgnoreCase(this.writeLockOwner)) {
                this.writeLockOwner = null;
                lock.writeLock().unlock();
            }
        }
    }

    public class IngredientSingleLockStrategy implements IngredientLockingStrategy {
        private String writeLockOwner;
        private final Set<String> readLockOwners = ConcurrentHashMap.newKeySet();
        private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();

        @Override
        public List<String> readLock(String owner, List<String> ingredients) {
            lock.readLock().lock();
            this.readLockOwners.add(owner);
            return ingredients;
        }

        @Override
        public List<String> writeLock(String owner, List<String> ingredients) {
            lock.writeLock().lock();
            this.writeLockOwner = owner;
            return ingredients;
        }

        @Override
        public void readUnLock(String owner, List<String> ingredients) {
            this.readLockOwners.remove(owner);
            lock.readLock().unlock();
        }

        @Override
        public void writeUnLock(String owner, List<String> ingredients) {
            this.writeLockOwner = null;
            lock.writeLock().unlock();
        }
    }

    public class IngredientMultiLockStrategy implements IngredientLockingStrategy {

        public final Map<String, IngredientLock> locks = new ConcurrentHashMap<>();

        @Override
        public List<String> readLock(String owner, List<String> ingredients) {
            Collections.sort(ingredients);
            return ingredients.stream().peek(ingredient ->
                locks.computeIfAbsent(ingredient, e -> new IngredientLock()).readLock(owner))
            .toList();
        }

        @Override
        public List<String> writeLock(String owner, List<String> ingredients) {
            Collections.sort(ingredients);
            return ingredients.stream()
                    .peek(ingredient -> locks.computeIfAbsent(ingredient, e -> new IngredientLock()).writeLock(owner))
            .toList();
        }

        @Override
        public void readUnLock(String owner, List<String> ingredients) {
            ingredients.sort(Collections.reverseOrder());
            ingredients.forEach(ingredient ->
                locks.computeIfAbsent(ingredient, e -> new IngredientLock()).readUnLock(owner));
        }

        @Override
        public void writeUnLock(String owner, List<String> ingredients) {
            ingredients.sort(Collections.reverseOrder());
            ingredients.forEach(ingredient ->
                locks.computeIfAbsent(ingredient, e -> new IngredientLock()).writeUnLock(owner));
        }
    }

    public class IngredientInventory {
        private final Map<String, DynamicMenuSystem.Ingredient> ingredients = new ConcurrentHashMap<>();
        private final DynamicMenuSystem.IngredientLockingStrategy lockingStrategy;

        public IngredientInventory(IngredientLockingStrategy lockingStrategy) {
            this.lockingStrategy = lockingStrategy;
        }

        public void add(String operatorId, String name, long quantity) {
            operatorId = Optional.ofNullable(operatorId).orElse(UUID.randomUUID().toString());
            List<String> ingredients = Collections.singletonList(name);
            lockingStrategy.readLock(operatorId, ingredients);
            try {
                Ingredient ingredient = this.ingredients.computeIfAbsent(name, Ingredient::new);
                ingredient.updateQuantityWithDelta(quantity);
            } finally {
                lockingStrategy.readUnLock(operatorId, ingredients);
            }
        }

        public boolean isAvailableOrThrowException(String operatorId, Map<String, Long> ingredientsWithQuantity, long quantity) throws IngredientNotAvailableException {
            operatorId = Optional.ofNullable(operatorId).orElse(UUID.randomUUID().toString());
            List<String> ingredients = ingredientsWithQuantity.keySet().stream().toList();

            lockingStrategy.readLock(operatorId, ingredients);
            try {
                for (Map.Entry<String, Long> entry : ingredientsWithQuantity.entrySet()) {
                    long requiredQuantity = entry.getValue() * quantity;
                    long availableQuantity = Optional.ofNullable(this.ingredients.get(entry.getKey()))
                            .map(Ingredient::getAvailable)
                            .orElse(0l);
                    if (availableQuantity < requiredQuantity)
                        throw new IngredientNotAvailableException(requiredQuantity, availableQuantity, entry.getKey());
                }
            } finally {
                lockingStrategy.readUnLock(operatorId, ingredients);
            }

            return true;
        }

        public void validateAndReduceAvailableIngredients(String operatorId, Map<String, Long> ingredientsWithQuantity, long quantity) throws IngredientNotAvailableException {
            operatorId = Optional.ofNullable(operatorId).orElse(UUID.randomUUID().toString());
            List<String> ingredients = ingredientsWithQuantity.keySet().stream().toList();

            isAvailableOrThrowException(operatorId, ingredientsWithQuantity, quantity);
            lockingStrategy.writeLock(operatorId, ingredients);
            try {
                isAvailableOrThrowException(operatorId, ingredientsWithQuantity, quantity);
                for (Map.Entry<String, Long> entry : ingredientsWithQuantity.entrySet()) {
                    long requiredQuantity = entry.getValue() * quantity;
                    Ingredient ingredient = this.ingredients.get(entry.getKey());
                    ingredient.updateQuantityWithDelta(-requiredQuantity);
                }
            } finally {
                lockingStrategy.writeUnLock(operatorId, ingredients);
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

    public static class OrderRequest {
        private final Map<String, Long> dishes;

        public OrderRequest(Map<String, Long> dishes) {
            this.dishes = new LinkedHashMap<>(dishes);
        }

        public Map<String, Long> getDishes() {
            return new HashMap<>(dishes);
        }

        public static final class OrderRequestBuilder {
            private final Map<String, Long> dishes = new HashMap<>();

            public OrderRequestBuilder add(String dishName, long quantity) {
                this.dishes.merge(dishName, quantity, Long::sum);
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
            this.dishes = dishes;
        }

        public static final class OrderResponseBuilder {
            private String orderId;
            private final Map<String, Long> dishes = new HashMap<>();

            public OrderResponseBuilder withOrderId(String orderId) {
                this.orderId = orderId;
                return this;
            }

            public OrderResponseBuilder withDish(String dish, Long quantity) {
                this.dishes.merge(dish, quantity, Long::sum);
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
            this.ingredientInventory.add(null, name, quantity);
        }

        public void addDish(String name, Map<String, Long> ingredients) {
            this.menu.addDish(name, ingredients);
        }

        public List<String> getDynamicMenu() {
            String operatorId = UUID.randomUUID().toString();
            return this.menu.getDishes()
                    .stream()
                    .filter(dish -> {
                        try {
                            return this.ingredientInventory.isAvailableOrThrowException(operatorId, dish.getIngredients(), 1);
                        } catch (IngredientNotAvailableException e) {
                            return false;
                        }
                    })
                    .map(Dish::getName)
                    .toList();
        }

        private void executeOrder(String operatorId, String dishName, long quantity) throws IngredientNotAvailableException {
            Dish dish = menu.getDish(dishName);
            this.ingredientInventory.validateAndReduceAvailableIngredients(operatorId, dish.getIngredients(), quantity);
        }

        public OrderResponse createOrder(OrderRequest orderRequest) {
            String orderId = UUID.randomUUID().toString();
            OrderResponseBuilder orderResponseBuilder = new OrderResponseBuilder();
            orderResponseBuilder.withOrderId(orderId);

            for (Map.Entry<String, Long> entry : orderRequest.getDishes().entrySet()) {
                try {
                    for (int i = 0; i < entry.getValue(); ++i) {
                        executeOrder(orderId, entry.getKey(), 1l);
                        orderResponseBuilder.withDish(entry.getKey(), 1l);
                    }
                } catch (IllegalArgumentException | IngredientNotAvailableException exception) {
                    System.out.println(exception.getMessage());
                }
            }

            return orderResponseBuilder.build();
        }
    }

    public class RestaurantFactory {

        public Restaurant generate(IngredientLockingStrategy ingredientLockingStrategy) {
            return new Restaurant(new Menu(), new IngredientInventory(ingredientLockingStrategy));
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
