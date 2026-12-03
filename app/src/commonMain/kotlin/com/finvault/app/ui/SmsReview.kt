package com.finvault.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.finvault.app.data.local.SmsObservationEntity
import com.finvault.app.data.repository.FinVaultRepository
import com.finvault.app.domain.ledger.TransactionCommand
import com.finvault.app.platform.Platform
import com.finvault.app.sms.ParsedSms
import com.finvault.app.sms.SmsParser

/** Decrypted body plus a fresh parse, used for suggestions in the UI. */
data class SmsDetails(val body: String, val parsed: ParsedSms?)

fun smsDetails(item: SmsObservationEntity): SmsDetails {
    val body = Platform.hooks.decryptSms(item.body)
    return SmsDetails(body, SmsParser.parse(body))
}

fun smsDraft(item: SmsObservationEntity, details: SmsDetails): TransactionDraft {
    val parsed = details.parsed
    val type = runCatching { TransactionCommand.Type.valueOf(item.suggestedType) }
        .getOrDefault(TransactionCommand.Type.EXPENSE)
    val category = parsed?.suggestedCategoryId
    return TransactionDraft(
        type = type,
        title = item.suggestedTitle.takeUnless { it == "SMS transaction" } ?: (parsed?.title ?: "Payment"),
        amountMinor = item.suggestedAmountMinor,
        occurredAt = item.receivedAt,
        fromAccountId = parsed?.suggestedAccountId ?: FinVaultRepository.BANK,
        toAccountId = parsed?.suggestedDestinationId ?: FinVaultRepository.CASH,
        expenseCategoryId = category?.takeIf { it.startsWith("expense_") } ?: FinVaultRepository.GENERAL_EXPENSE,
        incomeCategoryId = category?.takeIf { it.startsWith("income_") } ?: FinVaultRepository.OTHER_INCOME,
        note = (if (item.sender.startsWith("EMAIL:")) "From email · " else "From SMS · ") + prettySender(item.sender)
    )
}

fun draftToCommand(draft: TransactionDraft): TransactionCommand? {
    val amount = draft.amountMinor ?: return null
    return when (draft.type) {
        TransactionCommand.Type.EXPENSE -> TransactionCommand(
            draft.title, amount, draft.type,
            fromAccountId = draft.fromAccountId, categoryAccountId = draft.expenseCategoryId,
            note = draft.note, occurredAt = draft.occurredAt
        )
        TransactionCommand.Type.INCOME -> TransactionCommand(
            draft.title, amount, draft.type,
            toAccountId = draft.fromAccountId, categoryAccountId = draft.incomeCategoryId,
            note = draft.note, occurredAt = draft.occurredAt
        )
        TransactionCommand.Type.TRANSFER -> TransactionCommand(
            draft.title, amount, draft.type,
            fromAccountId = draft.fromAccountId, toAccountId = draft.toAccountId,
            note = draft.note, occurredAt = draft.occurredAt
        )
        TransactionCommand.Type.REFUND -> TransactionCommand(
            draft.title, amount, draft.type,
            toAccountId = draft.fromAccountId, categoryAccountId = draft.expenseCategoryId,
            note = draft.note, occurredAt = draft.occurredAt
        )
    }
}

/** Header shown above the form when reviewing an SMS in the bottom sheet. */
@Composable
fun SmsReviewHeader(item: SmsObservationEntity, details: SmsDetails) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (item.sender.startsWith("EMAIL:")) Icons.Rounded.Email else Icons.Rounded.Sms, null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "${prettySender(item.sender)} · ${dateTimeLabel(item.receivedAt)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(details.body, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.Top) {
            Icon(Icons.Rounded.Info, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(item.reviewNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}
