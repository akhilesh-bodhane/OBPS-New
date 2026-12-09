-- New Occupancy Certificate workflow (High Risk):
--   Architect -> Building Assistant -> Junior Engineer -> Assistant Estate Officer <-> Estate Officer -> Final OC
--   AEO NOT OK: back to Building Assistant / back to Junior Engineer / Reject (rejection notice)
--   Architect pays online after AEO approval; provisional OC is dropped (only the Final OC is generated, by Estate Officer)
--   Letter to Party can be initiated by Building Assistant and Assistant Estate Officer
-- Idempotent: every UPDATE matches on the OLD values, every INSERT is guarded by NOT EXISTS,
-- and everything is skipped on schemas that have no 'High Risk' OC rows (other tenants).

-- 1. JE -> AEO step (re-uses the row that previously went Building Assistant -> AEO "Final Approval Process initiated").
--    Must run before step 2, both rows share the same key today.
update eg_wf_matrix
   set currentstate = 'JE verification',
       pendingactions = 'Forwarded to JE for verification',
       validactions = 'Forward,Revert to BA'
 where objecttype = 'OccupancyCertificate' and additionalrule = 'High Risk'
   and currentstate = 'Registered' and pendingactions = 'Forwarded to check NOC updation'
   and nextstate = 'Final Approval Process initiated';

-- 2. Building Assistant -> Junior Engineer (was Building Assistant -> AEO).
update eg_wf_matrix
   set nextstate = 'JE verification',
       nextaction = 'Forwarded to JE for verification',
       nextdesignation = 'Junior Engineer Urban',
       nextstatus = 'NOC Updated',
       validactions = 'Forward'
 where objecttype = 'OccupancyCertificate' and additionalrule = 'High Risk'
   and currentstate = 'Registered' and pendingactions = 'Forwarded to check NOC updation'
   and nextstate = 'AEE Application Approval Pending';

-- 3. AEO buttons: Approve (OK / for payment), Reject, Revert to BA, Revert to JE (new).
update eg_wf_matrix
   set validactions = 'Approve,Reject,Revert to BA,Revert to JE'
 where objecttype = 'OccupancyCertificate' and additionalrule = 'High Risk'
   and currentstate = 'Final Approval Process initiated' and pendingactions = 'Occupancy certificate fee collection pending'
   and nextstate = 'Record Approved' and validactions = 'Approve,Reject,Revert to BA';

-- 4. Estate Officer before payment is received: only send back to AEO (Generate OC no longer offered here).
update eg_wf_matrix
   set validactions = 'Revert to AEO'
 where objecttype = 'OccupancyCertificate' and additionalrule = 'High Risk'
   and currentstate = 'Record Approved' and pendingactions = 'Occupancy certificate fee collection pending'
   and nextstate = 'Record Approved' and validactions = 'Generate Occupancy Certificate';

-- 5. Estate Officer after payment: generate the FINAL OC directly (button 'Inspection Approved' ends the workflow
--    and generates the final OC). No provisional OC, no JE inspection step after this.
update eg_wf_matrix
   set nextstate = 'END',
       nextaction = 'END',
       nextdesignation = 'Estate Officer',
       nextstatus = 'Order Issued to Applicant',
       validactions = 'Inspection Approved,Revert to AEO'
 where objecttype = 'OccupancyCertificate' and additionalrule = 'High Risk'
   and currentstate = 'Record Approved' and pendingactions = 'Forwarded to generate Occupancy Certificate'
   and nextstate = 'JE inspection';

-- 6. Rejection notice is now handled by the AEO (who rejects), was Building Assistant.
update eg_wf_matrix
   set nextdesignation = 'Assistant Estate Officer'
 where objecttype = 'OccupancyCertificate' and additionalrule = 'High Risk'
   and currentstate = 'Rejected' and nextstate = 'generate rejection notice'
   and nextdesignation = 'Building Assistant Urban';

-- 7. Letter to Party can be initiated by both Building Assistant and AEO.
update eg_wf_matrix
   set nextdesignation = 'Building Assistant Urban,Assistant Estate Officer'
 where objecttype = 'OccupancyCertificate' and additionalrule = 'High Risk'
   and currentstate in ('LP Initiated', 'LP Created') and nextdesignation = 'Building Assistant Urban';

-- 8. New 'Revert to JE' (AEO NOT OK -> Junior Engineer).
insert into eg_wf_matrix (id, department, objecttype, currentstate, currentstatus, pendingactions, currentdesignation, additionalrule, nextstate, nextaction, nextdesignation, nextstatus, validactions, fromqty, toqty, fromdate, todate)
select nextval('seq_eg_wf_matrix'), 'ANY', 'OccupancyCertificate', 'Revert to JE', NULL, 'Occupancy certificate fee collection pending', NULL, 'High Risk', 'Reverted to JE', 'Forwarded to JE after revert', 'Junior Engineer Urban', 'NOC Updated', 'Forward', NULL, NULL, '2019-01-01', '2099-04-01'
 where exists (select 1 from eg_wf_matrix where objecttype = 'OccupancyCertificate' and additionalrule = 'High Risk' and currentstate = 'JE verification')
   and not exists (select 1 from eg_wf_matrix where objecttype = 'OccupancyCertificate' and additionalrule = 'High Risk' and currentstate = 'Revert to JE');

-- 9. JE after revert forwards again to the AEO.
insert into eg_wf_matrix (id, department, objecttype, currentstate, currentstatus, pendingactions, currentdesignation, additionalrule, nextstate, nextaction, nextdesignation, nextstatus, validactions, fromqty, toqty, fromdate, todate)
select nextval('seq_eg_wf_matrix'), 'ANY', 'OccupancyCertificate', 'Reverted to JE', NULL, 'Forwarded to JE after revert', NULL, 'High Risk', 'Final Approval Process initiated', 'Occupancy certificate fee collection pending', 'Assistant Estate Officer', 'AEE Approval Completed', 'Forward,Revert to BA', NULL, NULL, '2019-01-01', '2099-04-01'
 where exists (select 1 from eg_wf_matrix where objecttype = 'OccupancyCertificate' and additionalrule = 'High Risk' and currentstate = 'JE verification')
   and not exists (select 1 from eg_wf_matrix where objecttype = 'OccupancyCertificate' and additionalrule = 'High Risk' and currentstate = 'Reverted to JE');
