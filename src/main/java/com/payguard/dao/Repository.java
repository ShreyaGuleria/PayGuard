package com.payguard.dao;

import java.sql.SQLException;
import java.util.List;

/** Defines the typed CRUD operations shared by the JDBC repositories. */
public interface Repository<T> {
    long create(T record) throws SQLException;

    T findById(long id) throws SQLException;

    List<T> findAll() throws SQLException;

    boolean update(T record) throws SQLException;

    boolean delete(long id) throws SQLException;
}
