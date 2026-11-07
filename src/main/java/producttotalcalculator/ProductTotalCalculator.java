package producttotalcalculator;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.List;
import java.util.Objects;

public class ProductTotalCalculator {

    public record Product(String name, Currency currency, BigDecimal value) {
        public Product {
            if (name == null || name.isBlank())
                throw new IllegalArgumentException("Product name cannot be blank");
            Objects.requireNonNull(currency, "Currency cannot be null");
            Objects.requireNonNull(value, "Value cannot be null");
        }
    }

    public record Money(BigDecimal amount, Currency currency) {
        public Money {
            Objects.requireNonNull(amount, "Amount cannot be null");
            Objects.requireNonNull(currency, "Currency cannot be null");
        }
    }

    public class NoCommonCurrencyException extends Exception {}

    public interface ProductTotalValueCalculator {
        Money calculate(List<Product> products) throws NoCommonCurrencyException;
    }

    public class DefaultProductTotalValueCalculator implements ProductTotalValueCalculator {

        @Override
        public Money calculate(List<Product> products) throws NoCommonCurrencyException {
            Objects.requireNonNull(products, "Products cannot be null");
            if (products.isEmpty())
                throw new IllegalArgumentException("Cannot calculate a total for an empty product list");
            Currency currency = Objects.requireNonNull(products.get(0), "Product cannot be null").currency();
            BigDecimal total = BigDecimal.ZERO;
            for (Product product : products) {
                Objects.requireNonNull(product, "Product cannot be null");
                if (!currency.equals(product.currency()))
                    throw new NoCommonCurrencyException();
                total = total.add(product.value());
            }
            return new Money(total, currency);
        }
    }

}
