package com.planelyx.api.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.planelyx.api.AbstractIntegrationTest;
import com.planelyx.api.domain.BankAccount;
import com.planelyx.api.domain.Category;
import com.planelyx.api.domain.CreditCard;
import com.planelyx.api.domain.Transaction;
import com.planelyx.api.domain.TransactionTemplate;
import com.planelyx.api.domain.enums.AccountType;
import com.planelyx.api.domain.enums.CategoryType;
import com.planelyx.api.domain.enums.RecurrenceType;
import com.planelyx.api.domain.enums.TransactionKind;
import com.planelyx.api.domain.enums.TransactionScope;
import com.planelyx.api.dto.BankAccountRequest;
import com.planelyx.api.dto.CategoryRequest;
import com.planelyx.api.dto.CreditCardRequest;
import com.planelyx.api.dto.TransactionRequest;
import com.planelyx.api.dto.TransactionSummaryResponse;
import com.planelyx.api.dto.TransactionTemplateRequest;
import com.planelyx.api.dto.TransactionUpdateRequest;
import com.planelyx.api.repository.TransactionRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

class TransactionServiceIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private TransactionService transactionService;

    @Autowired
    private BankAccountService bankAccountService;

    @Autowired
    private CategoryService categoryService;

    @Autowired
    private CreditCardService creditCardService;

    @Autowired
    private TransactionTemplateService transactionTemplateService;

    @Autowired
    private TransactionRepository transactionRepository;

    /**
     * The paged lookup issues a count query alongside the data query, and the spec carries a
     * left join fetch of the template. A fetch join is illegal in a count query, so without the
     * guard in TransactionService#fetchTemplate this throws rather than returning a page.
     */
    @Test
    void pagesWithoutTrippingOverTheTemplateFetchJoin() {
        Fixture fixture = seed(5);

        Page<Transaction> firstPage = transactionService.findAll(
                fixture.ownerId(),
                null,
                null,
                null,
                null,
                null,
                null,
                PageRequest.of(0, 2, TransactionService.NEWEST_FIRST));

        assertEquals(2, firstPage.getContent().size());
        assertEquals(5, firstPage.getTotalElements());
        assertEquals(3, firstPage.getTotalPages());
    }

    /** Same-day rows need a total ordering, or a row can land on two pages or on none. */
    @Test
    void pagingIsStableAcrossRowsSharingATransactionDate() {
        Fixture fixture = seedOnSingleDay(6);

        List<UUID> seen = new ArrayList<>();
        for (int page = 0; page < 3; page++) {
            transactionService
                    .findAll(
                            fixture.ownerId(),
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            PageRequest.of(page, 2, TransactionService.NEWEST_FIRST))
                    .forEach(transaction -> seen.add(transaction.getId()));
        }

        assertEquals(6, seen.size());
        assertEquals(6, Set.copyOf(seen).size(), "a row must not repeat across pages");
    }

    /**
     * The period filter still selects on the entry's own date, so August keeps showing the
     * installment that falls in August. What changes is where it sits: dated by the purchase, a
     * January purchase sorts below anything actually bought in August, the way an invoice reads.
     */
    @Test
    void listsAJanuaryInstallmentUnderAugustButBelowAugustsOwnPurchases() {
        Fixture fixture = base();
        CreditCard card = creditCardService.create(
                new CreditCardRequest(fixture.account().getId(), "Gold", "VISA", new BigDecimal("5000.00"), 10, 17),
                fixture.ownerId());

        transactionTemplateService.create(
                new TransactionTemplateRequest(
                        TransactionKind.CARD_CHARGE,
                        null,
                        card.getId(),
                        fixture.category().getId(),
                        "Sofa",
                        new BigDecimal("1200.00"),
                        RecurrenceType.INSTALLMENT,
                        LocalDate.of(2026, 1, 25),
                        12),
                fixture.ownerId());

        transactionService.create(
                new TransactionRequest(
                        TransactionKind.ACCOUNT_DEBIT,
                        fixture.account().getId(),
                        null,
                        fixture.category().getId(),
                        new BigDecimal("10.00"),
                        LocalDate.of(2026, 8, 5),
                        "Groceries"),
                fixture.ownerId());

        List<Transaction> august = transactionService
                .findAll(
                        fixture.ownerId(),
                        null,
                        null,
                        null,
                        null,
                        LocalDate.of(2026, 8, 1),
                        LocalDate.of(2026, 8, 31),
                        PageRequest.of(0, 25, TransactionService.NEWEST_FIRST))
                .getContent();

        assertEquals(2, august.size());
        assertEquals("Groceries", august.get(0).getDescription());
        assertEquals("Sofa", august.get(1).getDescription());
        assertEquals(8, august.get(1).getInstallmentNumber());
        assertEquals(LocalDate.of(2026, 8, 25), august.get(1).getTransactionDate());
        assertEquals(LocalDate.of(2026, 1, 25), august.get(1).getPurchaseDate());
    }

    @Test
    void filtersByKindServerSide() {
        Fixture fixture = seed(3);

        Page<Transaction> credits = transactionService.findAll(
                fixture.ownerId(),
                null,
                null,
                null,
                TransactionKind.ACCOUNT_CREDIT,
                null,
                null,
                PageRequest.of(0, 25, TransactionService.NEWEST_FIRST));

        assertEquals(1, credits.getTotalElements());
        assertTrue(credits.getContent().stream().allMatch(t -> t.getKind() == TransactionKind.ACCOUNT_CREDIT));
    }

    /** The summary spans the whole selection, not the page the client happens to hold. */
    @Test
    void summarizesTheWholeSelectionRegardlessOfPaging() {
        Fixture fixture = seed(3);

        TransactionSummaryResponse summary =
                transactionService.summarize(fixture.ownerId(), null, null, null, null, null, null);

        assertEquals(0, new BigDecimal("100.00").compareTo(summary.totalIncome()));
        assertEquals(0, new BigDecimal("20.00").compareTo(summary.totalExpense()));
        assertEquals(0, new BigDecimal("80.00").compareTo(summary.net()));
        assertEquals(3, summary.count());
    }

    @Test
    void deletingASingleInstallmentLeavesItsSiblings() {
        Series series = seedInstallments(3);

        transactionService.delete(series.middle().getId(), series.ownerId(), TransactionScope.SINGLE);

        List<Transaction> left = remaining(series);
        assertEquals(2, left.size());
        assertFalse(
                left.stream().anyMatch(t -> t.getId().equals(series.middle().getId())),
                "the targeted installment is the one that goes");
    }

    @Test
    void deletingFutureKeepsEarlierInstallments() {
        Series series = seedInstallments(3);

        transactionService.delete(series.middle().getId(), series.ownerId(), TransactionScope.FUTURE);

        List<Transaction> left = remaining(series);
        assertEquals(1, left.size(), "only the installment before the target survives");
        assertTrue(left.getFirst().getTransactionDate().isBefore(series.middle().getTransactionDate()));
    }

    @Test
    void deletingAllClearsTheSeriesAndStopsTheGenerator() {
        Series series = seedInstallments(3);

        transactionService.delete(series.middle().getId(), series.ownerId(), TransactionScope.ALL);

        assertEquals(0, remaining(series).size());
        assertFalse(
                transactionTemplateService
                        .findById(series.templateId(), series.ownerId())
                        .isActive(),
                "the template must be deactivated so the top-up job cannot regenerate the series");
    }

    /**
     * Amount and description spread across the series, but the date must not — moving every
     * sibling onto the target's date would collapse a monthly series onto one day.
     */
    @Test
    void updatingAllSpreadsFieldsButMovesOnlyTheTargetDate() {
        Series series = seedInstallments(3);
        LocalDate movedTo = LocalDate.of(2026, 12, 25);
        List<LocalDate> datesBefore = remaining(series).stream()
                .map(Transaction::getTransactionDate)
                .sorted()
                .toList();

        transactionService.update(
                series.middle().getId(),
                new TransactionUpdateRequest(
                        series.categoryId(), new BigDecimal("42.00"), movedTo, "Renamed", TransactionScope.ALL),
                series.ownerId());

        List<Transaction> after = remaining(series);
        assertEquals(3, after.size());
        assertTrue(after.stream().allMatch(t -> t.getDescription().equals("Renamed")));
        assertTrue(after.stream().allMatch(t -> new BigDecimal("42.00").compareTo(t.getAmount()) == 0));

        List<LocalDate> datesAfter =
                after.stream().map(Transaction::getTransactionDate).sorted().toList();
        assertEquals(1, countDifferences(datesBefore, datesAfter), "only the edited row may move");
        assertTrue(datesAfter.contains(movedTo));
    }

    private long countDifferences(List<LocalDate> before, List<LocalDate> after) {
        List<LocalDate> leftover = new ArrayList<>(before);
        after.forEach(leftover::remove);
        return leftover.size();
    }

    private List<Transaction> remaining(Series series) {
        return transactionRepository.findAllByTemplateId(series.templateId());
    }

    private record Series(UUID ownerId, UUID templateId, UUID categoryId, Transaction middle) {}

    /** An installment template of {@code count} monthly card charges, plus its middle occurrence. */
    private Series seedInstallments(int count) {
        UUID ownerId = newOwner();

        BankAccount account = bankAccountService.create(
                new BankAccountRequest("Checking", "Test Bank", AccountType.CHECKING, BigDecimal.ZERO, "BRL"), ownerId);

        CreditCard card = creditCardService.create(
                new CreditCardRequest(account.getId(), "Gold", "VISA", new BigDecimal("5000.00"), 10, 17), ownerId);

        Category category =
                categoryService.create(new CategoryRequest("Electronics", CategoryType.EXPENSE, null, null), ownerId);

        TransactionTemplate template = transactionTemplateService.create(
                new TransactionTemplateRequest(
                        TransactionKind.CARD_CHARGE,
                        null,
                        card.getId(),
                        category.getId(),
                        "Laptop",
                        new BigDecimal("300.00"),
                        RecurrenceType.INSTALLMENT,
                        LocalDate.of(2026, 8, 15),
                        count),
                ownerId);

        List<Transaction> occurrences = transactionRepository.findAllByTemplateId(template.getId()).stream()
                .sorted(Comparator.comparing(Transaction::getTransactionDate))
                .toList();

        return new Series(ownerId, template.getId(), category.getId(), occurrences.get(count / 2));
    }

    /**
     * A statement separates the two dates, so a caller reading one must be able to keep them apart.
     *
     * The shape here is the one that actually arrives: a card bought on 28 July posts on the August
     * invoice. Collapsing the purchase date onto the posting date loses the only field that still
     * says July, and every report grouping spending by when it was bought moves that money a month.
     */
    @Test
    void keepsAPurchaseDateThatPrecedesTheEntryDate() {
        Fixture fixture = base();

        Transaction filed = transactionService.create(
                new TransactionRequest(
                        TransactionKind.ACCOUNT_DEBIT,
                        fixture.account().getId(),
                        null,
                        fixture.category().getId(),
                        new BigDecimal("42.00"),
                        LocalDate.of(2026, 8, 3),
                        "Bookshop",
                        null,
                        LocalDate.of(2026, 7, 28)),
                fixture.ownerId());

        assertEquals(LocalDate.of(2026, 8, 3), filed.getTransactionDate());
        assertEquals(LocalDate.of(2026, 7, 28), filed.getPurchaseDate());
    }

    /**
     * The fallback every existing caller depends on. {@code purchase_date} is NOT NULL, so a request
     * without an opinion has to resolve to something rather than reaching the database as null.
     */
    @Test
    void fallsBackToTheEntryDateWhenNoPurchaseDateIsSent() {
        Fixture fixture = base();

        Transaction filed = transactionService.create(
                new TransactionRequest(
                        TransactionKind.ACCOUNT_DEBIT,
                        fixture.account().getId(),
                        null,
                        fixture.category().getId(),
                        new BigDecimal("42.00"),
                        LocalDate.of(2026, 8, 3),
                        "Bookshop"),
                fixture.ownerId());

        assertEquals(LocalDate.of(2026, 8, 3), filed.getTransactionDate());
        assertEquals(LocalDate.of(2026, 8, 3), filed.getPurchaseDate());
    }

    /** A day's spending filed at once lands as separate rows, each with its own amount. */
    @Test
    void createsEveryRowOfABatch() {
        Fixture fixture = base();

        List<Transaction> created = transactionService.createAll(
                List.of(
                        debit(fixture, "12.50", "Coffee"),
                        debit(fixture, "48.90", "Lunch"),
                        debit(fixture, "7.00", "Parking")),
                fixture.ownerId());

        assertEquals(3, created.size());
        assertEquals(3, totalFor(fixture));
        assertEquals(
                List.of("Coffee", "Lunch", "Parking"),
                created.stream().map(Transaction::getDescription).toList());
    }

    /** One bad row rolls back the rest, so a retry never files the good ones twice. */
    @Test
    void writesNothingWhenOneRowOfTheBatchIsRejected() {
        Fixture fixture = base();
        UUID reserved =
                adjustmentCategory(fixture.ownerId(), CategoryType.EXPENSE).getId();

        List<TransactionRequest> batch = List.of(
                debit(fixture, "12.50", "Coffee"),
                new TransactionRequest(
                        TransactionKind.ACCOUNT_DEBIT,
                        fixture.account().getId(),
                        null,
                        reserved,
                        new BigDecimal("5.00"),
                        LocalDate.of(2026, 8, 3),
                        "Sneaky adjustment"));

        assertThrows(IllegalArgumentException.class, () -> transactionService.createAll(batch, fixture.ownerId()));
        assertEquals(0, totalFor(fixture));
    }

    private static TransactionRequest debit(Fixture fixture, String amount, String description) {
        return new TransactionRequest(
                TransactionKind.ACCOUNT_DEBIT,
                fixture.account().getId(),
                null,
                fixture.category().getId(),
                new BigDecimal(amount),
                LocalDate.of(2026, 8, 3),
                description);
    }

    private long totalFor(Fixture fixture) {
        return transactionService
                .findAll(
                        fixture.ownerId(),
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        PageRequest.of(0, 50, TransactionService.NEWEST_FIRST))
                .getTotalElements();
    }

    private record Fixture(UUID ownerId, BankAccount account, Category category) {}

    /** One ACCOUNT_CREDIT of 100.00, then {@code count - 1} debits of 10.00 on separate days. */
    private Fixture seed(int count) {
        Fixture fixture = base();

        transactionService.create(
                new TransactionRequest(
                        TransactionKind.ACCOUNT_CREDIT,
                        fixture.account().getId(),
                        null,
                        fixture.category().getId(),
                        new BigDecimal("100.00"),
                        LocalDate.of(2026, 8, 1),
                        "Salary"),
                fixture.ownerId());

        for (int i = 1; i < count; i++) {
            transactionService.create(
                    new TransactionRequest(
                            TransactionKind.ACCOUNT_DEBIT,
                            fixture.account().getId(),
                            null,
                            fixture.category().getId(),
                            new BigDecimal("10.00"),
                            LocalDate.of(2026, 8, 1).plusDays(i),
                            "Spend " + i),
                    fixture.ownerId());
        }

        return fixture;
    }

    private Fixture seedOnSingleDay(int count) {
        Fixture fixture = base();

        for (int i = 0; i < count; i++) {
            transactionService.create(
                    new TransactionRequest(
                            TransactionKind.ACCOUNT_DEBIT,
                            fixture.account().getId(),
                            null,
                            fixture.category().getId(),
                            new BigDecimal("10.00"),
                            LocalDate.of(2026, 8, 1),
                            "Same day " + i),
                    fixture.ownerId());
        }

        return fixture;
    }

    private Fixture base() {
        UUID ownerId = newOwner();

        BankAccount account = bankAccountService.create(
                new BankAccountRequest("Checking", "Test Bank", AccountType.CHECKING, BigDecimal.ZERO, "BRL"), ownerId);

        Category category =
                categoryService.create(new CategoryRequest("General", CategoryType.EXPENSE, null, null), ownerId);

        return new Fixture(ownerId, account, category);
    }
}
