package ruleengine;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public class AbstractSyntaxTree {

    public interface ASTVisitor<R> {
        R visitLiteral(LiteralExpression expression);
        R visitIdentifier(IdentifierExpression expression);
        R visitBinaryExpression(BinaryExpression binaryExpression);
        R visitVariableDeclaration(VariableDeclaration variableDeclaration);
        R visitAssignment(AssignmentStatement assignmentStatement);
        R visitField(FieldExpression fieldExpression);
        R visitUnary(UnaryExpression unaryExpression);
    }

    public interface ASTNode {
        <R> R accept(ASTVisitor<R> visitor);
    }

    public interface Expression extends ASTNode {}

    public interface Statement extends ASTNode {}

    public record LiteralExpression(Object value) implements Expression {
        @Override
        public <R> R accept(ASTVisitor<R> visitor) {
            return visitor.visitLiteral(this);
        }
    }

    public record IdentifierExpression(String name) implements Expression {
        @Override
        public <R> R accept(ASTVisitor<R> visitor) {
            return visitor.visitIdentifier(this);
        }
    }

    public record FieldExpression(String path) implements Expression {
        @Override
        public <R> R accept(ASTVisitor<R> visitor) {
            return visitor.visitField(this);
        }
    }

    public enum Operator {
        AND, OR, NOT,
        EQ, NE, GT, LT, GTE, LTE,
        ADD, SUBTRACT, MULTIPLY, DIVIDE;
    }

    public record BinaryExpression(Expression left, Operator operator, Expression right) implements Expression {
        @Override
        public <R> R accept(ASTVisitor<R> visitor) {
            return visitor.visitBinaryExpression(this);
        }
    }

    public record VariableDeclaration(String type, String name, Expression initializer) implements Statement {
        @Override
        public <R> R accept(ASTVisitor<R> visitor) {
            return visitor.visitVariableDeclaration(this);
        }
    }

    public record AssignmentStatement(String variable, Expression expression) implements Statement {
        @Override
        public <R> R accept(ASTVisitor<R> visitor) {
            return visitor.visitAssignment(this);
        }
    }

    public record UnaryExpression(Operator operator, Expression expression) implements Expression {
        @Override
        public <R> R accept(ASTVisitor<R> visitor) {
            return visitor.visitUnary(this);
        }
    }

    public class Evaluator implements ASTVisitor<Object> {

        private final EvaluationContext context;

        public Evaluator(EvaluationContext context) {
            this.context = context;
        }


        @Override
        public Object visitLiteral(LiteralExpression node) {
            return node.value();
        }

        @Override
        public Object visitIdentifier(IdentifierExpression node) {
            if (!this.context.has(node.name()))
                throw new IllegalArgumentException("Undefined variable: " + node.name());
            return this.context.get(node.name());
        }
        @Override
        public Object visitBinaryExpression(BinaryExpression node) {
            Object left = node.left().accept(this);

            // Short-circuit evaluation
            if (node.operator() == Operator.AND)
                return toBoolean(left) && toBoolean(node.right().accept(this));

            if (node.operator() == Operator.OR)
                return toBoolean(left) || toBoolean(node.right().accept(this));

            Object right = node.right().accept(this);

            return switch (node.operator()) {
                case EQ -> equal(left, right);
                case NE -> !equal(left, right);

                case GT -> compare(left, right) > 0;
                case LT -> compare(left, right) < 0;
                case GTE -> compare(left, right) >= 0;
                case LTE -> compare(left, right) <= 0;

                case ADD -> number(left).add(number(right));
                case SUBTRACT -> number(left).subtract(number(right));

                default -> throw new IllegalArgumentException("Unsupported operator: " + node.operator());
            };
        }

        @Override
        public Object visitVariableDeclaration(VariableDeclaration node) {
            Object value = node.initializer().accept(this);
            this.context.put(node.name(), value);
            return null;
        }

        @Override
        public Object visitAssignment(AssignmentStatement node) {
            Object value = node.expression().accept(this);
            if (!this.context.has(node.variable()))
                throw new IllegalArgumentException("Undefined variable: " + node.variable());
            this.context.put(node.variable(), value);
            return null;
        }

        @Override
        public Object visitField(FieldExpression node) {
            return context.resolve(node.path());
        }

        @Override
        public Object visitUnary(UnaryExpression node) {
            Object value = node.expression().accept(this);
            return switch (node.operator()) {
                case NOT -> !toBoolean(value);
                case SUBTRACT -> number(value).negate();
                default -> throw new IllegalArgumentException("Unsupported unary operator");
            };
        }


        private boolean toBoolean(Object value) {
            if (value instanceof Boolean b)
                return b;
            throw new IllegalArgumentException("Expected boolean but got: " + value);
        }

        private BigDecimal number(Object value) {
            if (value instanceof Number n)
                return new BigDecimal(n.toString());
            throw new IllegalArgumentException("Expected number but got: " + value);
        }

        private boolean equal(Object a, Object b) {
            if (a == null || b == null)
                return a == b;
            if (a instanceof Number && b instanceof Number)
                return number(a).compareTo(number(b)) == 0;
            return a.equals(b);
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private int compare(Object a, Object b) {
            if (a instanceof Number && b instanceof Number)
                return number(a).compareTo(number(b));
            if (a instanceof String x && b instanceof String y)
                return x.compareTo(y);
            throw new IllegalArgumentException("Values are not comparable: " + a + ", " + b);
        }
    }

    public class EvaluationContext {
        private final Map<String, Object> variables;

        public EvaluationContext(Map<String, Object> variables) {
            this.variables = Map.copyOf(variables);
        }

        public Map<String, Object> getVariables() {
            return variables;
        }

        public Object resolve(String path) {
            Object current = variables;
            for (String part : path.split("\\.")) {
                if (!(current instanceof Map<?, ?> map))
                    throw new IllegalArgumentException("Cannot resolve field: " + path);
                if (!map.containsKey(part))
                    throw new IllegalArgumentException("Unknown field: " + path);
                current = map.get(part);
            }
            return current;
        }

        public Object get(String name) {
            return variables.get(name);
        }

        public boolean has(String name) {
            return variables.containsKey(name);
        }

        public void put(String name, Object value) {
            this.variables.put(name, value);
        }
    }

    public record Rule(
        String id,
        String description,
        int priority,
        Expression expression,
        boolean enabled) {}

    public class RuleRegistry {
        private final Map<String, Rule> rules = new ConcurrentHashMap<>();

        public void register(Rule rule) {
            rules.put(rule.id(), rule);
        }

        public void remove(String ruleId) {
            rules.remove(ruleId);
        }

        public Optional<Rule> get(String ruleId) {
            return Optional.ofNullable(rules.get(ruleId));
        }

        public List<Rule> getEnabledRules() {
            return rules.values()
                    .stream()
                    .filter(Rule::enabled)
                    .sorted(Comparator.comparingInt(Rule::priority).reversed())
                    .toList();
        }
    }

    public record RuleResult(
            String ruleId,
            boolean matched,
            String description) {}


    public class RuleEngine {
        private final RuleRegistry registry;

        public RuleEngine(RuleRegistry registry) {
            this.registry = registry;
        }

        public List<RuleResult> execute(EvaluationContext context) {
            List<RuleResult> results = new ArrayList<>();

            for (Rule rule : registry.getEnabledRules()) {
                ASTVisitor evaluator = new Evaluator(context);

                Object value = rule.expression().accept(evaluator);

                if (!(value instanceof Boolean matched))
                    throw new IllegalStateException("Rule must evaluate to boolean: " + rule.id());

                results.add(new RuleResult(rule.id(), matched, rule.description()));
            }
            return results;
        }
    }



    void main() {
        Map<String, Object> transaction = Map.of(
            "amount", 150000,
            "country", "US",
            "riskScore", 90,
            "isBlacklisted", false);
        Map<String, Object> input = Map.of("transaction", transaction);
        EvaluationContext context = new EvaluationContext(input);

        Expression amountCheck = new BinaryExpression(
            new FieldExpression("transaction.amount"),
            Operator.GT,
            new LiteralExpression(100000));

        Expression countryCheck = new BinaryExpression(
            new FieldExpression("transaction.country"),
            Operator.NE,
            new LiteralExpression("IN"));

        Expression riskCheck = new BinaryExpression(
            new FieldExpression("transaction.riskScore"),
            Operator.GT,
            new LiteralExpression(80));

        Expression combined = new BinaryExpression(
            new BinaryExpression(amountCheck, Operator.AND, countryCheck),
            Operator.AND,
            riskCheck);


        RuleRegistry registry = new RuleRegistry();
        Rule fraudRule = new Rule(
                "FRAUD_001",
                "High value international transaction",
                100,
                combined,
                true);
        registry.register(fraudRule);
        RuleEngine engine = new RuleEngine(registry);
        List<RuleResult> results = engine.execute(context);
        results.forEach(System.out::println);
    }
}
