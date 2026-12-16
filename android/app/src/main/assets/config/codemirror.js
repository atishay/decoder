/* Offline CodeMirror-compatible editor shim. The JSON editor remains usable on Android TV
 * without a CDN; the API is intentionally the small subset used by the configuration page. */
(function(){window.CodeMirror={fromTextArea:function(t){var w=document.createElement('textarea');w.value=t.value;w.className='CodeMirror';w.spellcheck=false;t.parentNode.replaceChild(w,t);return{getValue:function(){return w.value},setValue:function(v){w.value=v}}}}})();
