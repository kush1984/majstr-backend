package com.majstr.backend.repository;

/** COUNT and AVG of ratings in one row. */
public interface RatingStats {
    long getCnt();
    Double getAvg();
}
