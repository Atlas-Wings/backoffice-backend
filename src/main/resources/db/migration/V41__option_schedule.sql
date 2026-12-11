-- Option schedule (design/option-schedule-people-info): weekdays + fixed times or repeating windows. Existing
-- options run every day at their start times (mode fixed). startTimes stays: the times the schedule makes.
UPDATE products
SET options = (SELECT jsonb_agg(CASE WHEN o ? 'schedule' AND o -> 'schedule' <> 'null'::jsonb THEN o
                                     ELSE o || jsonb_build_object('schedule', jsonb_build_object(
                                         'weekdays', '["mon","tue","wed","thu","fri","sat","sun"]'::jsonb,
                                         'mode', 'fixed',
                                         'times', coalesce(o -> 'startTimes', '[]'::jsonb),
                                         'windows', '[]'::jsonb,
                                         'everyMinutes', null)) END ORDER BY t.n)
               FROM jsonb_array_elements(options) WITH ORDINALITY AS t(o, n))
WHERE jsonb_array_length(options) > 0;
