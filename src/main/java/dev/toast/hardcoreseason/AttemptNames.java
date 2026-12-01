package dev.toast.hardcoreseason;

final class AttemptNames {
    private AttemptNames() {
    }

    static String label(int number) {
        return "Attempt " + number;
    }

    static String folder(int number) {
        return Integer.toString(number);
    }
}
