package com.planelyx.api.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * Several transactions filed in one go — a day's spending gathered up and entered at the end of it.
 *
 * Each item is a whole {@link TransactionRequest} rather than a shared header plus slim rows. The
 * fields people repeat (date, card, category) are repeated by the client that keeps them sticky, so
 * the API has one shape to validate and nothing new to learn about which field wins on a conflict.
 *
 * The cap keeps a runaway client from writing an unbounded batch in one database transaction.
 */
public record TransactionBatchRequest(
        @NotEmpty @Size(max = TransactionBatchRequest.MAX_ITEMS)
        List<@Valid TransactionRequest> transactions) {

    public static final int MAX_ITEMS = 100;
}
