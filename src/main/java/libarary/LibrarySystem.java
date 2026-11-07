package libarary;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Goal
 * Implement a service that allows borrowing books from a library.
 * Rules
 * A book has an ISBN, title and available copies.
 * A user can borrow a book only if copies are available.
 * Borrowing decreases available copies.
 * Returning increases available copies.
 * Attempts to borrow unavailable books should result in an exception
 */
public class LibrarySystem {

    public class Book {
        private final String isbn;
        private final String title;

        public Book(String isbn, String title) {
            if (isbn == null || isbn.isBlank())
                throw new IllegalArgumentException("ISBN cannot be blank");
            if (title == null || title.isBlank())
                throw new IllegalArgumentException("Title cannot be blank");

            this.isbn = isbn;
            this.title = title;
        }

        public String getIsbn() {
            return isbn;
        }
    }

    public class BorrowableBook {
        private final Book book;
        private final AtomicInteger availableCopies = new AtomicInteger();

        public BorrowableBook(Book book) {
            this.book = book;
        }

        public void addCopies(int count) {
            availableCopies.addAndGet(count);
        }

        public boolean isAvailable() {
            return availableCopies.get() >= 1;
        }

        public boolean borrow() {
            while (true) {
                int available = availableCopies.get();
                if (available < 1) {
                    return false;
                }
                if (availableCopies.compareAndSet(available, available - 1)) {
                    return true;
                }
            }
        }

        public int returning() {
            return availableCopies.incrementAndGet();
        }
    }

    public enum BorrowStatus {
        CREATE, SUCCESS, RETURNED;
    }

    public class Borrow {
        private final String id;
        private final String isbn;
        private final String userId;
        private final ReentrantLock lock = new ReentrantLock();
        private BorrowStatus status = BorrowStatus.CREATE;

        public Borrow(String id, String isbn, String userId) {
            this.id = id;
            this.isbn = isbn;
            this.userId = userId;
        }

        public void returning() {
            setStatus(BorrowStatus.RETURNED);
        }

        void setStatus(BorrowStatus next) {
            boolean allowed =
                    (status == BorrowStatus.CREATE && next == BorrowStatus.SUCCESS)
                            || (status == BorrowStatus.SUCCESS && next == BorrowStatus.RETURNED);

            if (!allowed) {
                throw new IllegalStateException(
                        "Invalid transition from " + status + " to " + next);
            }
            this.status = next;
        }
    }

    public class Library {
        private final Map<String, BorrowableBook> books = new ConcurrentHashMap<>();
        private final Map<String, Borrow> borrows = new ConcurrentHashMap<>();

        public void addBook(Book book) {
            BorrowableBook existing = books.putIfAbsent(book.getIsbn(), new BorrowableBook(book));
            if (existing != null) {
                throw new IllegalArgumentException("Book already exists");
            }
        }

        public void addCopies(String isbn, int count) {
            if (count <= 0)
                throw new IllegalArgumentException("Count must be positive");
            get(isbn).addCopies(count);
        }

        public Borrow borrow(String userId, String isbn) throws BookNotAvailableException {
            BorrowableBook book = get(isbn);
            Borrow borrow = new Borrow(UUID.randomUUID().toString(), isbn, userId);
            borrows.put(borrow.id, borrow);
            if (!book.borrow()) {
                borrows.remove(borrow.id);
                throw new BookNotAvailableException(isbn);
            }
            borrow.setStatus(BorrowStatus.SUCCESS);
            return borrow;
        }

        public Borrow returning(String borrowId) {
            Borrow borrow = borrows.get(borrowId);
            if (borrow == null) {
                throw new BookNotBorrowedException("Borrow not found: " + borrowId);
            }

            BorrowableBook book = get(borrow.isbn);

            borrow.lock.lock();
            try {
                if (borrow.status != BorrowStatus.SUCCESS) {
                    throw new BookNotBorrowedException(
                            "Borrow is not returnable: " + borrowId);
                }

                book.returning();
                borrow.setStatus(BorrowStatus.RETURNED);
                return borrow;
            } finally {
                borrow.lock.unlock();
            }
        }

        private BorrowableBook get(String isbn) {
            return Optional.ofNullable(books.get(isbn))
                    .orElseThrow(() -> new IllegalArgumentException("No borrowable book for ISBN"));
        }
    }

    public class BookNotAvailableException extends Exception {
        private final String isbn;
        public BookNotAvailableException(String isbn) {
            this.isbn = isbn;
        }
    }

    public static class BookNotBorrowedException extends RuntimeException {
        public BookNotBorrowedException(String message) {
            super(message);
        }
    }

}
