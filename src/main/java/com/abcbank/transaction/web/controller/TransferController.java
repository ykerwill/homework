package com.abcbank.transaction.web.controller;

import com.abcbank.transaction.dto.ErrorResponse;
import com.abcbank.transaction.dto.TransferReceipt;
import com.abcbank.transaction.dto.TransferRequest;
import com.abcbank.transaction.service.TransferService;
import com.abcbank.transaction.util.TransferValidator;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/transfers", produces = MediaType.APPLICATION_JSON_VALUE)
public class TransferController {

    private final TransferService transfers;

    public TransferController(TransferService transfers) {
        this.transfers = transfers;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> transfer(@RequestBody TransferRequest request) {
        MDC.put("transactionId", request.getTransactionId());
        return response(transfers.transfer(request));
    }

    @GetMapping("/{transactionId}")
    public ResponseEntity<?> getReceipt(@PathVariable String transactionId) {
        TransferValidator.requireTransactionId(transactionId);
        MDC.put("transactionId", transactionId);
        return response(transfers.getReceipt(transactionId));
    }

    private ResponseEntity<?> response(TransferReceipt receipt) {
        if (receipt.isSuccessful()) {
            return ResponseEntity.ok(receipt);
        }
        return ResponseEntity.ok(new ErrorResponse(receipt.getStatusCode()));
    }
}
