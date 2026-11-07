package paymentwallet;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

public class PaymentWalletSystem {

    public class Wallet {
        private final String id;
        private final AtomicReference<Double> balance = new AtomicReference<>(0D);

        public Wallet(String id) {
            this.id = id;
        }

        public void add(double amount) {
            while (true) {
                Double expected = balance.get();
                if (expected + amount < 0)
                    throw new IllegalStateException("Not enough balance");
                if (balance.compareAndSet(expected, expected + amount)) {
                    return;
                }
            }
        }
    }

    public enum WalletTransactionStatus {
        INITIATE, PROCESSING, SUCCESS, FAIL
    }

    public enum WalletTransactionType {
        DEBIT, CREDIT
    }

    public class WalletTransaction {
        private final String id;
        private final WalletTransactionType transactionType;
        private final double amount;
        private WalletTransactionStatus status = WalletTransactionStatus.INITIATE;
        private final Instant createdAt;

        public WalletTransaction(String id, WalletTransactionType transactionType, double amount) {
            this.id = id;
            this.transactionType = transactionType;
            this.amount = amount;
            this.createdAt = Instant.now();
        }
    }

    public class TransferTransaction {
        public final String id;
        private final double amount;
        private final String debitWalletId;
        private final String creditWalletId;
        private final String debitTransactionId;
        private final String creditTransactionId;
        private WalletTransactionStatus debitTransactionStatus;
        private WalletTransactionStatus creditTransactionStatus;

        public TransferTransaction(String id, double amount, String debitWalletId, String creditWalletId, String debitTransactionId, String creditTransactionId) {
            this.id = id;
            this.amount = amount;
            this.debitWalletId = debitWalletId;
            this.creditWalletId = creditWalletId;
            this.debitTransactionId = debitTransactionId;
            this.creditTransactionId = creditTransactionId;
        }
    }

    public class PaymentSystem {
        private final Map<String, Wallet> wallets = new ConcurrentHashMap<>();
        private final AtomicLong idGenerator = new AtomicLong();
        private final AtomicLong walletTransactionIdGenerator = new AtomicLong();
        private final AtomicLong transferTransactionIdGenerator = new AtomicLong();
        private final Map<String, WalletTransaction> walletTransactions = new ConcurrentHashMap<>();

        private final Map<String, TransferTransaction> transferTransactions = new HashMap<>();

        public String addWallet() {
            String id = String.valueOf(idGenerator.incrementAndGet());
            wallets.put(id, new Wallet(id));
            return id;
        }

        public WalletTransaction debit(String walletId, double amount) {
            // validate amount
            Wallet wallet = Optional.ofNullable(wallets.get(walletId)).orElseThrow();
            String id = String.valueOf(walletTransactionIdGenerator.incrementAndGet());
            return debit(id, wallet, amount);
        }

        private WalletTransaction debit(String transactionId, Wallet wallet, double amount) {
            WalletTransaction transaction = new WalletTransaction(transactionId, WalletTransactionType.DEBIT, amount);
            walletTransactions.put(transaction.id, transaction);
            synchronized (wallet) {
                if (!WalletTransactionStatus.INITIATE.equals(transaction.status))
                    throw new IllegalStateException();
                try {
                    wallet.add(-amount);
                } catch (Exception ex) {
                    transaction.status = WalletTransactionStatus.FAIL;
                    return transaction;
                }
                transaction.status = WalletTransactionStatus.SUCCESS;
            }
            return transaction;
        }

        public WalletTransaction credit(String walletId, double amount) {
            Wallet wallet = Optional.ofNullable(wallets.get(walletId)).orElseThrow();
            String id = String.valueOf(walletTransactionIdGenerator.incrementAndGet());
            return debit(id, wallet, amount);
        }

        private WalletTransaction credit(String transactionId, Wallet wallet, double amount) {
            // validate amount
            WalletTransaction transaction = new WalletTransaction(transactionId, WalletTransactionType.CREDIT, amount);
            walletTransactions.put(transaction.id, transaction);
            synchronized (wallet) {
                if (!WalletTransactionStatus.INITIATE.equals(transaction.status))
                    throw new IllegalStateException();
                wallet.add(amount);
                transaction.status = WalletTransactionStatus.SUCCESS;
            }
            return transaction;
        }

        public TransferTransaction transfer(String debitWalletId, String creditWalletId, double amount) {
            Wallet debitWallet = Optional.ofNullable(wallets.get(debitWalletId)).orElseThrow();
            Wallet creditWallet = Optional.ofNullable(wallets.get(creditWalletId)).orElseThrow();

            String debitWalletTransactionId = String.valueOf(walletTransactionIdGenerator.incrementAndGet());
            String creditWalletTransactionId = String.valueOf(walletTransactionIdGenerator.incrementAndGet());
            TransferTransaction transaction = new TransferTransaction(String.valueOf(transferTransactionIdGenerator.incrementAndGet()), amount, debitWalletId, creditWalletId, debitWalletTransactionId, creditWalletTransactionId);
            transferTransactions.put(transaction.id, transaction);

            WalletTransaction debitTransaction = debit(transaction.debitTransactionId, debitWallet, amount);
            if (!WalletTransactionStatus.SUCCESS.equals(debitTransaction.status))
                throw new IllegalStateException();

            WalletTransaction creditTransaction = credit(transaction.debitTransactionId, creditWallet, amount);
            if (!WalletTransactionStatus.SUCCESS.equals(creditTransaction.status))
                throw new IllegalStateException();
            return transaction;
        }
    }


}
