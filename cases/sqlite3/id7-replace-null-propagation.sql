-- Bug 7 (SQLite): the NULL-propagation behaviour of replace(X,Y,Z) is not
-- documented, and the third argument still changes the result when Y does not
-- occur in X.
-- Component: C5 (Argument Rewriting). Status: fixed upstream.
-- The documented rewrite "if Y does not occur in X, Z is never used" is what
-- the rule repository encodes; the second call below violates it.
SELECT replace('abcdef', 'z', NULL);
SELECT replace('abcdef', 'z', 'changed');
-- Expected: 'abcdef' from both calls
-- Observed: NULL then 'abcdef' (3.30.1 and 3.53.x)
