class Total {
<<<<<<< ours
    int total() {
        try {
            int total = 0;
            return total;
        } catch (RuntimeException e) {
            throw e;
        }
    }
||||||| base
    int total() {
        int total = 0;
        return total;
    }
=======
    int total() {
        int total = 0;
        total += 1;
        return total;
    }
>>>>>>> theirs
}
