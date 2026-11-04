package com.afwsamples.testdpc.policy.selfcontrol;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Curated master database of search engines for Self-Control Browser & WebView policies.
 * 
 * Supports:
 * 1. Major verified search engines with SafeSearch compatibility
 * 2. Over 700 alternative, proxy, meta, and regional search engines curated from enterprise blocklists
 * 3. Three policy enforcement modes: Unrestricted, Block Alternative Engines, Strict Allowlist
 */
public class SearchEngineCatalog {

  public static final int MODE_UNRESTRICTED = 0;
  public static final int MODE_BLOCK_ALTERNATIVES = 1;
  public static final int MODE_STRICT_ALLOWLIST = 2;

  public static final String KEY_SEARCH_ENGINE_MODE = "self_control_search_engine_mode";
  public static final String KEY_ALLOWED_MAJOR_ENGINES = "self_control_allowed_major_engines";

  public static class MajorEngine {
    public final String id;
    public final String displayName;
    public final String description;
    public final String[] domains;
    public final boolean defaultAllowed;

    public MajorEngine(String id, String displayName, String description, String[] domains, boolean defaultAllowed) {
      this.id = id;
      this.displayName = displayName;
      this.description = description;
      this.domains = domains;
      this.defaultAllowed = defaultAllowed;
    }
  }

  public static final MajorEngine[] MAJOR_ENGINES = new MajorEngine[] {
      new MajorEngine(
          "google",
          "Google Search",
          "Global search engine (Subject to ForceGoogleSafeSearch policy)",
          new String[] {
              "google.com", "google.co.uk", "google.ca", "google.de", "google.fr",
              "google.it", "google.es", "google.nl", "google.com.au", "google.co.in",
              "google.co.jp", "google.com.br", "google.com.mx", "google.ru", "google.pl",
              "cse.google.com"
          },
          true),
      new MajorEngine(
          "duckduckgo",
          "DuckDuckGo",
          "Privacy-focused engine with built-in SafeSearch enforcement",
          new String[] {"duckduckgo.com", "duck.com", "start.duckduckgo.com", "html.duckduckgo.com"},
          true),
      new MajorEngine(
          "bing",
          "Microsoft Bing",
          "Major search engine (Supports enforced SafeSearch)",
          new String[] {"bing.com", "bingj.com"},
          true),
      new MajorEngine(
          "brave",
          "Brave Search",
          "Independent privacy search engine and index",
          new String[] {"search.brave.com", "brave.com"},
          false),
      new MajorEngine(
          "startpage",
          "Startpage",
          "Private search results with zero tracking",
          new String[] {"startpage.com"},
          false),
      new MajorEngine(
          "ecosia",
          "Ecosia",
          "Eco-friendly search engine dedicated to reforestation",
          new String[] {"ecosia.org"},
          false),
      new MajorEngine(
          "qwant",
          "Qwant",
          "European privacy search engine",
          new String[] {"qwant.com", "lite.qwant.com"},
          false),
      new MajorEngine(
          "swisscows",
          "Swisscows",
          "Family-safe Swiss privacy search engine with strict content filtering",
          new String[] {"swisscows.com"},
          false),
      new MajorEngine(
          "kagi",
          "Kagi Search",
          "High-quality ad-free subscription search engine",
          new String[] {"kagi.com"},
          false),
      new MajorEngine(
          "mojeek",
          "Mojeek",
          "Independent web crawler search engine based in the UK",
          new String[] {"mojeek.com", "mojeek.co.uk"},
          false),
      new MajorEngine(
          "yahoo",
          "Yahoo Search",
          "Yahoo search portal powered by Bing index",
          new String[] {"search.yahoo.com", "yahoo.com", "yahoo.co.jp"},
          false),
      new MajorEngine(
          "searx",
          "SearX / SearXNG",
          "Decentralized metasearch engine aggregators",
          new String[] {"searx.me", "searx.org", "searxng.org", "searx.be", "searx.info", "priv.au"},
          false),
      new MajorEngine(
          "yandex",
          "Yandex",
          "Leading Russian search engine and portal",
          new String[] {"yandex.com", "yandex.ru", "yandex.eu", "yandex.fr", "yandex.com.tr"},
          false),
      new MajorEngine(
          "baidu",
          "Baidu",
          "Leading Chinese search engine and portal",
          new String[] {"baidu.com", "m.baidu.com", "baidu.co.th"},
          false)
  };

  /**
   * Curated catalog of alternative, meta, proxy, and regional search engine root domains.
   * Collapsed and deduplicated from master blocklists to eliminate redundant subdomains and adware junk.
   */
  public static final String[] ALTERNATIVE_ROOT_DOMAINS = new String[] {
      "1.cz", "118700.se", "1188.cz", "123people.com", "1881.no", "1el.ru",
      "1und1.de", "258.com", "2881.com", "360.cn", "abacho.at", "abacho.ch",
      "abacho.co.uk", "abacho.com", "abacho.de", "abacho.es", "abacho.fr", "abacho.it",
      "abcsok.no", "acoon.de", "activesearchresults.com", "agava.ru", "agent55.com", "agropoisk.ru",
      "aguea.com", "ahmia.fi", "alexa.com", "alhea.com", "aliceadsl.fr", "all.by",
      "allaverksamheter.se", "alleba.com", "allefragen.net", "allesklar.at", "allesklar.ch", "allesklar.de",
      "alltheinternet.com", "alltheweb.com", "alohafind.com", "alot.com", "altavista.com", "altavista.de",
      "altavista.fr", "alterivsta.org", "anazitisis.gr", "andisearch.com", "ano-kato.com", "anoox.com",
      "ansearch.com", "antso.cn", "aol.ca", "aol.co.uk", "aol.com", "aol.com.au",
      "aol.com.mx", "aol.de", "aol.fr", "aol.it", "aolsearch.com", "aolsvc.de",
      "apexoo.com", "apocalx.net", "apollo.lv", "apollo7.co.uk", "apollo7.de", "aport.ru",
      "arama.com", "arcano.net", "arcor.de", "arianna.com", "aristotele.net", "ask.co.uk",
      "ask.com", "askboth.com", "askkids.com", "astiango.com", "auone.jp", "austronaut.at",
      "avast.com", "avg.com", "avira.com", "avira.net", "azione.jp", "b1.org",
      "babygo.fr", "babylon.com", "base-search.net", "behjoo.com", "behold.cc", "benefind.de",
      "biomed-search.com", "blackle.com", "blekko.com", "blinde-kuh.de", "blinkx.com", "blippex.org",
      "blogdigger.com", "blogpulse.com", "bluewin.ch", "boardreader.com", "bt.com", "buscar.com.br",
      "canoe.ca", "carrot2.org", "casttv.com", "ccu.edu.tw", "ceek.jp", "centil-europe.at",
      "centil-europe.ch", "centrum.cz", "cercato.it", "charter.net", "chatzum.com", "chedot.com",
      "claro-search.com", "clewwa.de", "clipflakes.tv", "clix.pt", "cluuz.com", "coccoc.com",
      "codavr.ru", "colorof.com", "comcast.net", "compfight.com", "compuserve.com", "conduit.com",
      "cosmoage.com", "crawler.com", "creativecommons.org", "cristalys.com", "cs.com", "cuil.com",
      "daemon-search.com", "darkoogle.com", "dasoertliche.de", "dastelefonbuch.de", "daum.net", "deeperweb.com",
      "delfi.ee", "delfi.lt", "delfi.lv", "deligoo.de", "delta-search.com", "deutscheseiten.de",
      "devilfinder.com", "die-kraehe.de", "digg.com", "digibib.net", "dir.com", "directory-hound.com",
      "diri.bg", "disconnect.me", "discounto.de", "dmoz.org", "dogpile.com", "dolphin-browser.jp",
      "doona.fr", "draze.com", "earthlink.net", "echonimo.com", "ecloud.global", "ecofreek.com",
      "egerin.com", "ekoru.org", "elisa.net", "ellpedia.com", "elmundo.es", "elocalfinder.com",
      "eniro.se", "entireweb.com", "enxogo.com", "eo.st", "epicbrowser.com", "epicsearch.in",
      "etools.ch", "eudict.eu", "eurip.com", "euroseek.com", "everyclick.com", "everystockphoto.com",
      "exactseek.com", "exalead.com", "exalead.fr", "excite.co.jp", "excite.co.uk", "excite.com",
      "excite.de", "excite.es", "excite.fr", "excite.it", "excite.nl", "f-secure.com",
      "facemoods.com", "facesaerch.com", "factbites.com", "faroo.com", "fastbot.de", "fastbrowsersearch.com",
      "fastweb.it", "fbdownloader.com", "fejus.com", "financiero.de", "finday.com", "findelio.com",
      "findhurtig.dk", "findicons.com", "findsounds.com", "findx.com", "fireball.de", "firstsfind.com",
      "fixsuche.de", "flix.de", "fmworld.net", "foofind.is", "fooooo.com", "fooxx.com",
      "forelook.com", "forestle.mobi", "forestle.org", "forumkereso.hu", "foxtab.com", "francite.com",
      "free.fr", "freecause.com", "freenet.de", "fresheye.com", "friendfeed.com", "frogfind.com",
      "funmoods.com", "fuzzfind.com", "fzk.de", "geegain.com", "genieo.com", "geona.com",
      "geona.net", "gfsoso.com", "giapeto.com", "gibiru.com", "gigablast.com", "givewater.com",
      "gizike.hu", "gjlg.com", "glarysoft.com", "globososo.com", "gmx.com", "gmx.net",
      "gnadenmeer.de", "gokookygo.net", "gomeo.com", "goodsearch.com", "goofram.com", "gooofullsearch.com",
      "gooru.pl", "gopher.com", "gougou.com", "gowiz.eu", "goyellow.de", "graball.com",
      "greenmaven.com", "gsc.q", "hakia.com", "handycafe.com", "hao123.com", "haosou.com",
      "heapr.com", "hidemysearches.com", "highbeam.com", "hispavista.com", "hit-parade.com", "hiyo.com",
      "holmes.ge", "hooseek.com", "hotbot.com", "hulbee.com", "iboogie.com", "icerocket.com",
      "iconfinder.com", "iconlet.com", "icons-search.com", "iconseeker.com", "iconspedia.com", "icq.com",
      "ifacnet.com", "ilse.nl", "iltrovatore.it", "imense.com", "imente.com", "imesh.com",
      "iminent.com", "in.ua", "inbox.com", "incogna.com", "incredibar.com", "incredimail.com",
      "inetmonster.com", "infinitysearch.co", "info.com", "infoseek.fr", "infospace.com", "infotiger.com",
      "inspsearch.com", "interia.pl", "intute.ac.uk", "iol.pt", "ipl.org", "iplay.com",
      "isearch.com", "iseek.com", "isodelen.se", "iusseek.com", "iwwb.de", "ixquick.com",
      "ixquick.de", "jaan.be", "jabse.com", "jamasp.com", "johu.hu", "jojoyou.org",
      "jubii.dk", "jungle-spider.de", "junglekey.com", "junglekey.fr", "juno.com", "jword.jp",
      "jyxo.cz", "k9safesearch.com", "kanoodle.com", "kartoo.com", "kataweb.it", "kensaq.com",
      "kidrex.org", "kingsoft.jp", "kiwee.com", "klaboseni.cz", "kobe-u.ac.jp", "kvasir.no",
      "kwzf.net", "laban.vn", "labnol.org", "laiesken.net", "lapozz.hu", "laquadrature.net",
      "latne.lv", "leit.is", "lemoteur.fr", "lenovo.com", "leonardo.it", "lexisweb.com",
      "lexxe.com", "libero.it", "lilo.org", "lixam.de", "ljpoisk.ru", "lo.st",
      "lookallweb.com", "lookany.com", "lookseek.com", "looksmart.com", "lukol.com", "lullar.com",
      "luna.tv", "lycos.com", "maailm.com", "macroglossa.com", "magentic.com", "magportal.com",
      "mail.ru", "mamma.com", "managedq.com", "manyget.com", "meinestadt.de", "merobase.com",
      "meta-spinner.de", "meta.ua", "metabear.ru", "metabot.ru", "metabrain.ru", "metacrawler.com",
      "metacrawler.de", "metager.de", "metager.org", "metager2.de", "metascroll.com", "metaseek.nl",
      "meteora.de", "ministerien.net", "mirostart.com", "mister-wong.com", "mister-wong.de", "monocles.de",
      "monstercrawler.com", "moresearch.biz", "morfeo.sk", "mozbot.co.uk", "mozbot.com", "mozbot.fr",
      "msn.com", "multisearching.com", "mundusearch.com", "mwmbl.org", "myallsearch.com", "mysearch.com",
      "myspace.com", "myway.com", "mywebsearch.com", "najdi.si", "nan.so", "nate.com",
      "naver.com", "ne.jp", "need2find.com", "neeva.com", "nerdydata.com", "neti.ee",
      "netluchs.de", "netscape.com", "netsprint.pl", "newslookup.com", "nifty.com", "nigma.ru",
      "nihilscio.it", "nintendo.co.jp", "odiasearch.com", "oeko-anbieter.de", "offerbox.com", "ok.hu",
      "omgili.com", "omnimedicalsearch.com", "onelook.com", "onesearch.com", "oneseek.de", "onet.pl",
      "onionlandsearchengine.com", "onionsearchengine.com", "online.no", "only-search.com", "oolone.com", "opentext.com",
      "optuszoo.com.au", "orange.es", "orange.fr", "oscobo.co.uk", "oskope.com", "panjoy.com",
      "paperball.de", "parseek.com", "pcriot.com", "pdffinder.net", "peekyou.com", "peoplecheck.de",
      "peoplepc.com", "pepesearch.com", "pesquisar.org", "petalsearch.com", "picfindr.com", "picfog.com",
      "picsearch.com", "pipl.com", "pixolu.de", "plazoo.com", "plusnetwork.com", "poisk.ru",
      "polycola.com", "polymeta.com", "pptsearch365.com", "presearch.com", "printfu.org", "privacywall.org",
      "private.sh", "qbyrd.com", "qip.ru", "qmamu.com", "qrobe.it", "qsensei.com",
      "qualigo.at", "qualigo.ch", "qualigo.de", "qualigo.nl", "qualityimagesearch.com", "quertle.info",
      "querycat.com", "radioscout.org", "rakuten.co.jp", "rambler.ru", "recipebridge.com", "rediff.com",
      "redz.com", "reference.com", "refseek.com", "rf.gd", "rightdao.com", "riksdelen.se",
      "ripple.org", "roozzy.com", "roysearch.com", "rpmfind.net", "rr.com", "rsssearchhub.com",
      "safehomepage.com", "salam.ir", "sapo.pt", "scandoo.com", "scirus.com", "scour.com",
      "scrubtheweb.com", "search-results.com", "search.ch", "search.com", "search.ee", "search.io",
      "search66.com", "searchalot.com", "searchboth.net", "searchcanvas.com", "searchco.de", "searchcompletion.com",
      "searchencrypt.com", "searches.com", "searchezee.com", "searchgby.com", "searchhippo.com", "searchirc.com",
      "searchlock.com", "searchmedica.co.uk", "searchmobileonline.com", "searchnigeria.net", "searchqu.com", "searchteam.com",
      "searchy.co.uk", "searchya.com", "seeaarch.com", "seek.fr", "seek.se", "seekfu.com",
      "seeks-project.info", "seesaa.jp", "seesources.com", "semager.de", "sency.com", "sengine.info",
      "setooz.com", "seznam.cz", "sgyba.com", "sharelook.fr", "shodanhq.com", "sify.com",
      "silobreaker.com", "similarpages.com", "similarsitesearch.com", "similicio.us", "simmani.com", "sitedebusca.com",
      "siteslikesites.com", "skynet.be", "slidefinder.net", "slider.com", "slikk.com", "sm.cn",
      "sm.de", "smartaddressbar.com", "smartshopping.com", "snap.do", "snappyfingers.com", "so.com",
      "social-searcher.com", "softonic.com", "sogou.com", "soku.com", "soorsa.com", "soso.com",
      "spacetime.com", "speedbit.com", "sperse.com", "spezify.com", "spokeo.com", "sputnik.ru",
      "spysee.jp", "squikoo.com", "squishysquashysearch.com", "srpko.com", "stagram.com", "start.fyi",
      "startab.me", "startpagina.nl", "startsiden.no", "startupbin.com", "stinkyteddy.com", "stylig.com",
      "suche.info", "suchen.de", "suchmaschine.com", "suchnase.de", "surfcanyon.com", "surfwax.com",
      "sweetim.com", "sweetsearch.com", "sysoon.com", "t-online.de", "talimba.com", "talktalk.co.uk",
      "targ8.com", "tarmot.com", "tattoodle.com", "tdc.dk", "technorati.com", "teoma.com",
      "terra.cl", "terra.com", "terra.com.br", "terra.es", "thenet1.com", "thiv.net",
      "thunderstone.com", "tineye.com", "tinker.com", "tiscali.cz", "tiscali.it", "tixuma.de",
      "toile.com", "toolbarhome.com", "toppreise.ch", "topsite.com", "topsy.com", "tor.link",
      "torry.io", "traveltimeplatform.com", "tripat.de", "trooker.com", "trouvez.com", "trovando.it",
      "trovarapido.com", "trusted-search.com", "turboscout.com", "twicsy.com", "twingine.com", "twingly.com",
      "twipho.net", "twithority.com", "ucr.edu", "umbc.edu", "unbubble.eu", "uni-hannover.de",
      "uol.com.br", "url.org", "username.ro", "v9.com", "vadlo.com", "vatrouver.com",
      "vebidoo.de", "vector.us", "verbase.com", "verizon.com", "veryicon.com", "vi-view.com",
      "vigoos.com", "vinden.nl", "vindex.nl", "virgilio.it", "virtuallrc.com", "visto.gr",
      "visvo.com", "voila.fr", "volny.cz", "volunia.com", "vs-maschinenbau.de", "walhello.com",
      "walhello.de", "walhello.info", "walhello.nl", "walla.co.il", "wbsrch.com", "web.de",
      "web.nl", "webc-i.com", "webcrawler.com", "webfetch.com", "webnocular.com", "weborama.fr",
      "websearch.com", "webssearches.com", "webwombat.com.au", "wedoo.com", "wiki.com", "winamp.com",
      "wink.com", "witch.de", "woopie.jp", "wotbox.com", "wow.com", "wp.pl",
      "wyw.hu", "x-recherche.com", "xaarky.es", "xayn.com", "yabado.de", "yabigo.com",
      "yam.com", "yamli.com", "yasni.at", "yasni.ch", "yasni.co.uk", "yasni.com",
      "yasni.de", "yatedo.com", "yatedo.fr", "yellowmap.de", "yep.com", "yippy.com",
      "yometa.com", "yottos.ru", "you.com", "youdao.com", "yougoo.fr", "yummly.com",
      "zanran.com", "zapmeta.com", "zeekly.com", "zeppy.io", "zhongsou.com", "zoek.nl",
      "zoeken.nl", "zonealarm.com", "zoohoo.cz", "zoominfo.com", "zoznam.sk", "zum.com",
      "zuula.com", "zxuso.com",
  };

  private static Set<String> sAllAlternativeRootsSet;

  private static synchronized Set<String> getAlternativeRootsSet() {
    if (sAllAlternativeRootsSet == null) {
      sAllAlternativeRootsSet = new HashSet<>(Arrays.asList(ALTERNATIVE_ROOT_DOMAINS));
    }
    return sAllAlternativeRootsSet;
  }

  public static int getSearchEngineMode(Context context) {
    return SelfControlManager.getPrefs(context).getInt(KEY_SEARCH_ENGINE_MODE, MODE_UNRESTRICTED);
  }

  public static void setSearchEngineModeDirect(Context context, int mode) {
    SelfControlManager.getPrefs(context).edit().putInt(KEY_SEARCH_ENGINE_MODE, mode).apply();
    SelfControlManager.removePendingChange(context, SelfControlManager.ACTION_TYPE_SET_SEARCH_ENGINE_MODE);
    SelfControlManager.applyBrowserAndWebViewPolicies(context);
  }

  public static Set<String> getAllowedMajorEngineIds(Context context) {
    SharedPreferences prefs = SelfControlManager.getPrefs(context);
    Set<String> saved = prefs.getStringSet(KEY_ALLOWED_MAJOR_ENGINES, null);
    if (saved != null) {
      return new HashSet<>(saved);
    }
    Set<String> defaults = new HashSet<>();
    for (MajorEngine engine : MAJOR_ENGINES) {
      if (engine.defaultAllowed) {
        defaults.add(engine.id);
      }
    }
    return defaults;
  }

  public static void setAllowedMajorEngineIdsDirect(Context context, Set<String> ids) {
    SelfControlManager.getPrefs(context).edit().putStringSet(KEY_ALLOWED_MAJOR_ENGINES, new HashSet<>(ids)).apply();
    SelfControlManager.removePendingChange(context, SelfControlManager.ACTION_TYPE_SET_ALLOWED_SEARCH_ENGINES);
    SelfControlManager.applyBrowserAndWebViewPolicies(context);
  }

  /**
   * Returns all search engine domains that must be blocked under the current active policy.
   */
  public static List<String> getBlockedDomainsForPolicy(Context context) {
    int mode = getSearchEngineMode(context);
    if (mode == MODE_UNRESTRICTED) {
      return Collections.emptyList();
    }

    Set<String> blocked = new LinkedHashSet<>();
    Set<String> allowedIds = getAllowedMajorEngineIds(context);

    // If Strict Allowlist mode, block any major engines that are NOT allowed
    if (mode == MODE_STRICT_ALLOWLIST) {
      for (MajorEngine engine : MAJOR_ENGINES) {
        if (!allowedIds.contains(engine.id)) {
          blocked.addAll(Arrays.asList(engine.domains));
        }
      }
    }

    // In both MODE_BLOCK_ALTERNATIVES and MODE_STRICT_ALLOWLIST, block all alternative engines
    blocked.addAll(Arrays.asList(ALTERNATIVE_ROOT_DOMAINS));

    return new ArrayList<>(blocked);
  }

  /**
   * Fast check for on-screen URL or domain blocking in accessibility service.
   */
  public static boolean isSearchEngineDomainBlocked(Context context, String host) {
    if (TextUtils.isEmpty(host)) {
      return false;
    }
    int mode = getSearchEngineMode(context);
    if (mode == MODE_UNRESTRICTED) {
      return false;
    }

    String cleanHost = host.trim().toLowerCase(Locale.ROOT);
    // Strip scheme and path if present
    if (cleanHost.startsWith("http://")) {
      cleanHost = cleanHost.substring(7);
    } else if (cleanHost.startsWith("https://")) {
      cleanHost = cleanHost.substring(8);
    }
    int slashIdx = cleanHost.indexOf('/');
    if (slashIdx >= 0) {
      cleanHost = cleanHost.substring(0, slashIdx);
    }
    int portIdx = cleanHost.indexOf(':');
    if (portIdx >= 0) {
      cleanHost = cleanHost.substring(0, portIdx);
    }

    // Check Major Engines
    if (mode == MODE_STRICT_ALLOWLIST) {
      Set<String> allowedIds = getAllowedMajorEngineIds(context);
      for (MajorEngine engine : MAJOR_ENGINES) {
        for (String d : engine.domains) {
          if (cleanHost.equals(d) || cleanHost.endsWith("." + d)) {
            return !allowedIds.contains(engine.id);
          }
        }
      }
    }

    // Check Alternative Roots
    Set<String> altRoots = getAlternativeRootsSet();
    for (String root : altRoots) {
      if (cleanHost.equals(root) || cleanHost.endsWith("." + root)) {
        return true;
      }
    }

    return false;
  }

  public static String getModeSummary(Context context) {
    int mode = getSearchEngineMode(context);
    switch (mode) {
      case MODE_BLOCK_ALTERNATIVES:
        return "🛡️ Alternative Engines Blocked — 720+ unvetted search engines blocked to prevent SafeSearch bypass";
      case MODE_STRICT_ALLOWLIST:
        int allowedCount = getAllowedMajorEngineIds(context).size();
        return "🔒 Strict Allowlist — Only " + allowedCount + " approved search engines allowed; all others blocked";
      case MODE_UNRESTRICTED:
      default:
        return "🌐 Unrestricted — All web search engines accessible";
    }
  }
}
