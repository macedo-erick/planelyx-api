package com.planelyx.api.web;

import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.planelyx.api.domain.BankAccount;
import com.planelyx.api.domain.Category;
import com.planelyx.api.domain.Transaction;
import com.planelyx.api.domain.enums.TransactionKind;
import com.planelyx.api.security.CurrentUser;
import com.planelyx.api.security.SecurityConfig;
import com.planelyx.api.service.TransactionService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(TransactionController.class)
@Import({SecurityConfig.class, CurrentUser.class})
class TransactionControllerTest {

    private static final UUID OWNER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private static final UUID ACCOUNT_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private static final UUID CATEGORY_ID = UUID.fromString("33333333-3333-3333-3333-333333333333");

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private TransactionService transactionService;

    @Test
    void filesABatchAndAnswersWithEveryCreatedRow() throws Exception {
        when(transactionService.createAll(anyList(), any()))
                .thenReturn(List.of(transaction("Coffee", "12.50"), transaction("Lunch", "48.90")));

        mockMvc.perform(post("/api/transactions/batch")
                        .with(jwt().jwt(jwt -> jwt.subject(OWNER_ID.toString())))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(batch(item("Coffee", "12.50"), item("Lunch", "48.90"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].description").value("Coffee"))
                .andExpect(jsonPath("$[1].amount").value(48.90));
    }

    @Test
    void rejectsAnEmptyBatch() throws Exception {
        mockMvc.perform(post("/api/transactions/batch")
                        .with(jwt().jwt(jwt -> jwt.subject(OWNER_ID.toString())))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(batch()))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(transactionService);
    }

    /** Each row is validated like a single POST, so one bad amount stops the whole batch. */
    @Test
    void rejectsABatchWithAnInvalidRow() throws Exception {
        mockMvc.perform(post("/api/transactions/batch")
                        .with(jwt().jwt(jwt -> jwt.subject(OWNER_ID.toString())))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(batch(item("Coffee", "12.50"), item("Refund?", "-3.00"))))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(transactionService);
    }

    private static String batch(String... items) {
        return "{\"transactions\":[" + String.join(",", items) + "]}";
    }

    private static String item(String description, String amount) {
        return """
                {"kind":"ACCOUNT_DEBIT","bankAccountId":"%s","categoryId":"%s",\
                "amount":%s,"transactionDate":"2026-08-03","description":"%s"}""".formatted(ACCOUNT_ID, CATEGORY_ID, amount, description);
    }

    private static Transaction transaction(String description, String amount) {
        return Transaction.builder()
                .id(UUID.randomUUID())
                .ownerId(OWNER_ID)
                .kind(TransactionKind.ACCOUNT_DEBIT)
                .bankAccount(BankAccount.builder().id(ACCOUNT_ID).build())
                .category(Category.builder().id(CATEGORY_ID).build())
                .amount(new BigDecimal(amount))
                .transactionDate(LocalDate.of(2026, 8, 3))
                .purchaseDate(LocalDate.of(2026, 8, 3))
                .description(description)
                .paid(true)
                .build();
    }
}
