package com.nium.virtualcard.card.application;

import org.springframework.stereotype.Component;

import java.security.SecureRandom;

/**
 * Generates 16-digit card numbers: 15 random digits (first one non-zero, so the value always has 16 digits and
 * fits a long) followed by a Luhn check digit. Uniqueness is enforced by the primary key, not here.
 */
@Component
public class CardNumberGenerator {
    private static final int BODY_DIGITS = 15;

    private final SecureRandom random = new SecureRandom();

    public long next() {
        int[] digits = new int[BODY_DIGITS];
        digits[0] = 1 + random.nextInt(9);
        for (int i = 1; i < BODY_DIGITS; i++) {
            digits[i] = random.nextInt(10);
        }

        long number = 0;
        for (int digit : digits) {
            number = number * 10 + digit;
        }
        return number * 10 + luhnCheckDigit(digits);
    }

    public static boolean isValid(long number) {
        String text = Long.toString(number);
        int sum = 0;
        for (int i = 0; i < text.length(); i++) {
            int digit = text.charAt(text.length() - 1 - i) - '0';
            if (i % 2 == 1) {
                digit *= 2;
                if (digit > 9) {
                    digit -= 9;
                }
            }
            sum += digit;
        }
        return text.length() == BODY_DIGITS + 1 && sum % 10 == 0;
    }

    private static int luhnCheckDigit(int[] body) {
        int sum = 0;
        // The check digit will sit at position 0 from the right, so the last body digit is at position 1 and doubled.
        for (int i = 0; i < body.length; i++) {
            int digit = body[body.length - 1 - i];
            if (i % 2 == 0) {
                digit *= 2;
                if (digit > 9) {
                    digit -= 9;
                }
            }
            sum += digit;
        }
        return (10 - sum % 10) % 10;
    }
}
