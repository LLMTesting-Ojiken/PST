-- Listing 6 (paper): SIGN() answers a non-numeric argument instead of returning
-- NULL, so the original query and the variant that replaces the argument agree
-- where the documented rule requires them to differ.
-- Component: C5 (Argument Rewriting).
--
-- Availability: the builds that ship ext/misc/extension-functions.c (for example
-- the Xerial JDBC driver 3.30.1, where PRAGMA function_list reports sign with
-- builtin=0) register SIGN(). A build without that extension has no SIGN() at all;
-- from 3.35 the math functions are core and SIGN() is builtin=1.
SELECT SIGN('abc');
-- Expected NULL; observed 0.0 on 3.30.1 with the extension
SELECT SIGN('8abc');
-- Expected NULL; observed 1.0 on 3.30.1 with the extension
-- Both rows return NULL from 3.36.0 on.
