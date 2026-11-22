package com.afwsamples.testdpc.policy.selfcontrol;

import android.content.Context;
import android.content.SharedPreferences;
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
    public final boolean supportsSafeSearch;
    public final String safeSearchUrlTemplate;

    public MajorEngine(
        String id,
        String displayName,
        String description,
        String[] domains,
        boolean defaultAllowed,
        boolean supportsSafeSearch,
        String safeSearchUrlTemplate) {
      this.id = id;
      this.displayName = displayName;
      this.description = description;
      this.domains = domains;
      this.defaultAllowed = defaultAllowed;
      this.supportsSafeSearch = supportsSafeSearch;
      this.safeSearchUrlTemplate = safeSearchUrlTemplate;
    }
  }

  public static final MajorEngine[] MAJOR_ENGINES = new MajorEngine[] {
      new MajorEngine(
          "google",
          "Google Search",
          "Global search engine (Strict SafeSearch enforced via ForceGoogleSafeSearch & URL policy)",
          new String[] {
              "google.com", "google.co.uk", "google.ca", "google.de", "google.fr",
              "google.it", "google.es", "google.nl", "google.com.au", "google.co.in",
              "google.co.jp", "google.com.br", "google.com.mx", "google.ru", "google.pl",
              "google.com.tr", "google.co.kr", "google.com.sa", "google.com.eg", "google.com.ar",
              "google.se", "google.ch", "google.be", "google.at", "google.ae",
              "google.com.sg", "google.com.tw", "google.com.hk", "google.co.id", "google.co.th",
              "google.com.vn", "google.com.ua", "google.co.za", "google.co.nz", "google.ie",
              "google.pt", "google.gr", "google.cz", "google.ro", "google.hu",
              "google.dk", "google.fi", "google.no", "cse.google.com"
          },
          true,
          true,
          "https://www.google.com/search?q={searchTerms}&safe=active"),
      new MajorEngine(
          "duckduckgo",
          "DuckDuckGo",
          "Privacy-focused engine (Supports strict SafeSearch via safe.duckduckgo.com / kp=1)",
          new String[] {"duckduckgo.com", "duck.com", "start.duckduckgo.com", "html.duckduckgo.com", "lite.duckduckgo.com", "safe.duckduckgo.com"},
          true,
          true,
          "https://safe.duckduckgo.com/?q={searchTerms}&kp=1"),
      new MajorEngine(
          "bing",
          "Microsoft Bing",
          "Major search engine (Supports strict SafeSearch via adlt=strict)",
          new String[] {"bing.com", "bingj.com", "cn.bing.com"},
          true,
          true,
          "https://www.bing.com/search?q={searchTerms}&adlt=strict"),
      new MajorEngine(
          "brave",
          "Brave Search",
          "Independent privacy search engine (Supports SafeSearch filter)",
          new String[] {"search.brave.com"},
          false,
          true,
          "https://search.brave.com/search?q={searchTerms}&safesearch=strict"),
      new MajorEngine(
          "startpage",
          "Startpage",
          "Private search results powered by Google/Bing",
          new String[] {"startpage.com"},
          false,
          true,
          "https://www.startpage.com/do/search?q={searchTerms}"),
      new MajorEngine(
          "ecosia",
          "Ecosia",
          "Eco-friendly search engine (Supports SafeSearch filter)",
          new String[] {"ecosia.org"},
          false,
          true,
          "https://www.ecosia.org/search?q={searchTerms}&safesearch=2"),
      new MajorEngine(
          "qwant",
          "Qwant",
          "European privacy search engine (Supports strict SafeSearch s=2)",
          new String[] {"qwant.com", "lite.qwant.com"},
          false,
          true,
          "https://www.qwant.com/?q={searchTerms}&s=2"),
      new MajorEngine(
          "swisscows",
          "Swisscows",
          "Family-safe Swiss privacy search engine with built-in strict adult filtering",
          new String[] {"swisscows.com"},
          false,
          true,
          "https://swisscows.com/en/web?query={searchTerms}"),
      new MajorEngine(
          "kagi",
          "Kagi Search",
          "Subscription search engine",
          new String[] {"kagi.com"},
          false,
          true,
          "https://kagi.com/search?q={searchTerms}"),
      new MajorEngine(
          "mojeek",
          "Mojeek",
          "Independent UK web crawler search engine",
          new String[] {"mojeek.com", "mojeek.co.uk"},
          false,
          true,
          "https://www.mojeek.com/search?q={searchTerms}&safe=1"),
      new MajorEngine(
          "yahoo",
          "Yahoo Search",
          "Yahoo search portal (⚠️ Weak SafeSearch enforcement — keep blocked for strict protection)",
          new String[] {"search.yahoo.com", "search.yahoo.co.jp"},
          false,
          false,
          "https://search.yahoo.com/search?p={searchTerms}"),
      new MajorEngine(
          "searx",
          "SearX / SearXNG",
          "Decentralized metasearch aggregators (⚠️ Unfiltered proxy instances)",
          new String[] {"searx.me", "searx.org", "searxng.org", "searx.be", "searx.info", "priv.au", "searx.work", "searx.tiekoetter.com"},
          false,
          false,
          "https://searx.be/search?q={searchTerms}"),
      new MajorEngine(
          "yandex",
          "Yandex",
          "Russian search engine (⚠️ Common SafeSearch & image filter bypass vector)",
          new String[] {"yandex.com", "yandex.ru", "yandex.eu", "yandex.fr", "yandex.com.tr", "ya.ru", "yandex.by", "yandex.kz"},
          false,
          false,
          "https://yandex.com/search/?text={searchTerms}"),
      new MajorEngine(
          "baidu",
          "Baidu",
          "Chinese search engine and portal (⚠️ Does not honor standard SafeSearch)",
          new String[] {"baidu.com", "m.baidu.com", "baidu.co.th"},
          false,
          false,
          "https://www.baidu.com/s?wd={searchTerms}")
  };

  /**
   * High-priority active alternative, AI, metasearch, regional, and dark-web search engines.
   * Placed first in Chromium's URLBlocklist so the 1,000-entry browser cap never drops active engines.
   */
  public static final String[] HIGH_PRIORITY_ALTERNATIVE_DOMAINS = new String[] {
      "perplexity.ai", "you.com", "phind.com", "andisearch.com", "yep.com", "presearch.com",
      "gibiru.com", "metager.org", "metager.de", "dogpile.com", "webcrawler.com", "info.com",
      "ask.com", "ask.co.uk", "aol.com", "aolsearch.com", "naver.com", "daum.net",
      "seznam.cz", "coccoc.com", "sogou.com", "so.com", "360.cn", "haosou.com",
      "go.mail.ru", "rambler.ru", "petalsearch.com", "lukol.com", "ahmia.fi",
      "tor.link", "onionlandsearchengine.com", "onionsearchengine.com", "millionshort.com",
      "oscobo.co.uk", "infinitysearch.co", "hulbee.com", "monocles.de", "etools.ch",
      "entireweb.com", "zapmeta.com", "yippy.com", "exalead.com", "fresheye.com",
      "goo.ne.jp", "rakuten.co.jp", "auone.jp", "walla.co.il", "wp.pl", "onet.pl",
      "interia.pl", "libero.it", "virgilio.it", "tiscali.it", "freenet.de",
      "fireball.de", "suchen.de", "eniro.se", "kvasir.no", "startsiden.no", "jubii.dk",
      "ilse.nl", "vinden.nl", "zoeken.nl", "najdi.si", "centrum.cz", "zoznam.sk",
      "ok.hu", "meta.ua", "all.by", "lycos.com", "metacrawler.com", "excite.com",
      "ixquick.com", "blekko.com", "cuil.com", "hotbot.com", "teoma.com", "alhea.com",
      "search.com", "search.ch", "searchencrypt.com", "searchlock.com", "privacywall.org",
      "private.sh", "ekoru.org", "lilo.org", "benefind.de", "givewater.com", "goodsearch.com"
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
      "avira.net", "azione.jp", "b1.org", "babygo.fr", "babylon.com", "base-search.net",
      "behjoo.com", "behold.cc", "benefind.de", "biomed-search.com", "blackle.com", "blekko.com",
      "blinde-kuh.de", "blinkx.com", "blippex.org", "blogdigger.com", "blogpulse.com", "bluewin.ch",
      "boardreader.com", "buscar.com.br", "canoe.ca", "carrot2.org", "casttv.com", "ceek.jp",
      "centil-europe.at", "centil-europe.ch", "centrum.cz", "cercato.it", "chatzum.com", "chedot.com",
      "claro-search.com", "clewwa.de", "clipflakes.tv", "clix.pt", "cluuz.com", "coccoc.com",
      "codavr.ru", "colorof.com", "compfight.com", "compuserve.com", "conduit.com", "cosmoage.com",
      "crawler.com", "cristalys.com", "cs.com", "cuil.com", "daemon-search.com", "darkoogle.com",
      "dasoertliche.de", "dastelefonbuch.de", "daum.net", "deeperweb.com", "delfi.ee", "delfi.lt",
      "delfi.lv", "deligoo.de", "delta-search.com", "deutscheseiten.de", "devilfinder.com", "die-kraehe.de",
      "digibib.net", "dir.com", "directory-hound.com", "diri.bg", "disconnect.me", "discounto.de",
      "dmoz.org", "dogpile.com", "dolphin-browser.jp", "doona.fr", "draze.com", "earthlink.net",
      "echonimo.com", "ecloud.global", "ecofreek.com", "egerin.com", "ekoru.org", "elisa.net",
      "ellpedia.com", "elmundo.es", "elocalfinder.com", "eniro.se", "entireweb.com", "enxogo.com",
      "eo.st", "epicbrowser.com", "epicsearch.in", "etools.ch", "eudict.eu", "eurip.com",
      "euroseek.com", "everyclick.com", "everystockphoto.com", "exactseek.com", "exalead.com", "exalead.fr",
      "excite.co.jp", "excite.co.uk", "excite.com", "excite.de", "excite.es", "excite.fr",
      "excite.it", "excite.nl", "facemoods.com", "facesaerch.com", "factbites.com", "faroo.com",
      "fastbot.de", "fastbrowsersearch.com", "fastweb.it", "fbdownloader.com", "fejus.com", "financiero.de",
      "finday.com", "findelio.com", "findhurtig.dk", "findsounds.com", "findx.com", "fireball.de",
      "firstsfind.com", "fixsuche.de", "flix.de", "fmworld.net", "foofind.is", "fooooo.com",
      "fooxx.com", "forelook.com", "forestle.mobi", "forestle.org", "forumkereso.hu", "foxtab.com",
      "francite.com", "freecause.com", "freenet.de", "fresheye.com", "friendfeed.com", "frogfind.com",
      "funmoods.com", "fuzzfind.com", "fzk.de", "geegain.com", "genieo.com", "geona.com",
      "geona.net", "gfsoso.com", "giapeto.com", "gibiru.com", "gigablast.com", "givewater.com",
      "gizike.hu", "gjlg.com", "glarysoft.com", "globososo.com", "gnadenmeer.de", "gokookygo.net",
      "gomeo.com", "goodsearch.com", "goofram.com", "gooofullsearch.com", "gooru.pl", "gopher.com",
      "gougou.com", "gowiz.eu", "goyellow.de", "graball.com", "greenmaven.com", "hakia.com",
      "handycafe.com", "hao123.com", "haosou.com", "heapr.com", "hidemysearches.com", "highbeam.com",
      "hispavista.com", "hit-parade.com", "hiyo.com", "holmes.ge", "hooseek.com", "hotbot.com",
      "hulbee.com", "iboogie.com", "icerocket.com", "iconfinder.com", "iconlet.com", "icons-search.com",
      "iconseeker.com", "iconspedia.com", "icq.com", "ifacnet.com", "ilse.nl", "iltrovatore.it",
      "imense.com", "imente.com", "imesh.com", "iminent.com", "inbox.com", "incogna.com",
      "incredibar.com", "incredimail.com", "inetmonster.com", "infinitysearch.co", "info.com", "infoseek.fr",
      "infospace.com", "infotiger.com", "inspsearch.com", "interia.pl", "iol.pt", "ipl.org",
      "iplay.com", "isearch.com", "iseek.com", "isodelen.se", "iusseek.com", "iwwb.de",
      "ixquick.com", "ixquick.de", "jaan.be", "jabse.com", "jamasp.com", "johu.hu",
      "jojoyou.org", "jubii.dk", "jungle-spider.de", "junglekey.com", "junglekey.fr", "juno.com",
      "jword.jp", "jyxo.cz", "k9safesearch.com", "kanoodle.com", "kartoo.com", "kataweb.it",
      "kensaq.com", "kidrex.org", "kingsoft.jp", "kiwee.com", "klaboseni.cz", "kvasir.no",
      "kwzf.net", "laban.vn", "labnol.org", "laiesken.net", "lapozz.hu", "laquadrature.net",
      "latne.lv", "leit.is", "lemoteur.fr", "leonardo.it", "lexisweb.com", "lexxe.com",
      "libero.it", "lilo.org", "lixam.de", "ljpoisk.ru", "lo.st", "lookallweb.com",
      "lookany.com", "lookseek.com", "looksmart.com", "lukol.com", "lullar.com", "luna.tv",
      "lycos.com", "maailm.com", "macroglossa.com", "magentic.com", "magportal.com", "mamma.com",
      "managedq.com", "manyget.com", "meinestadt.de", "merobase.com", "meta-spinner.de", "meta.ua",
      "metabear.ru", "metabot.ru", "metabrain.ru", "metacrawler.com", "metacrawler.de", "metager.de",
      "metager.org", "metager2.de", "metascroll.com", "metaseek.nl", "meteora.de", "ministerien.net",
      "mirostart.com", "mister-wong.com", "mister-wong.de", "monocles.de", "monstercrawler.com", "moresearch.biz",
      "morfeo.sk", "mozbot.co.uk", "mozbot.com", "mozbot.fr", "multisearching.com", "mundusearch.com",
      "mwmbl.org", "myallsearch.com", "mysearch.com", "myway.com", "mywebsearch.com", "najdi.si",
      "nan.so", "nate.com", "naver.com", "need2find.com", "neeva.com", "nerdydata.com",
      "neti.ee", "netluchs.de", "netscape.com", "netsprint.pl", "newslookup.com", "nifty.com",
      "nigma.ru", "nihilscio.it", "odiasearch.com", "oeko-anbieter.de", "offerbox.com", "ok.hu",
      "omgili.com", "omnimedicalsearch.com", "onelook.com", "onesearch.com", "oneseek.de", "onet.pl",
      "onionlandsearchengine.com", "onionsearchengine.com", "online.no", "only-search.com", "oolone.com", "opentext.com",
      "optuszoo.com.au", "orange.es", "oscobo.co.uk", "oskope.com", "panjoy.com", "paperball.de",
      "parseek.com", "pcriot.com", "pdffinder.net", "peekyou.com", "peoplecheck.de", "peoplepc.com",
      "pepesearch.com", "pesquisar.org", "petalsearch.com", "picfindr.com", "picfog.com", "picsearch.com",
      "pipl.com", "pixolu.de", "plazoo.com", "plusnetwork.com", "poisk.ru", "polycola.com",
      "polymeta.com", "pptsearch365.com", "presearch.com", "printfu.org", "privacywall.org", "private.sh",
      "qbyrd.com", "qip.ru", "qmamu.com", "qrobe.it", "qsensei.com", "qualigo.at",
      "qualigo.ch", "qualigo.de", "qualigo.nl", "qualityimagesearch.com", "quertle.info", "querycat.com",
      "radioscout.org", "rakuten.co.jp", "rambler.ru", "recipebridge.com", "rediff.com", "redz.com",
      "reference.com", "refseek.com", "rightdao.com", "riksdelen.se", "ripple.org", "roozzy.com",
      "roysearch.com", "rpmfind.net", "rr.com", "rsssearchhub.com", "safehomepage.com", "salam.ir",
      "scandoo.com", "scirus.com", "scour.com", "scrubtheweb.com", "search-results.com", "search.ch",
      "search.com", "search.ee", "search.io", "search66.com", "searchalot.com", "searchboth.net",
      "searchcanvas.com", "searchco.de", "searchcompletion.com", "searchencrypt.com", "searches.com", "searchezee.com",
      "searchgby.com", "searchhippo.com", "searchirc.com", "searchlock.com", "searchmedica.co.uk", "searchmobileonline.com",
      "searchnigeria.net", "searchqu.com", "searchteam.com", "searchy.co.uk", "searchya.com", "seeaarch.com",
      "seek.fr", "seek.se", "seekfu.com", "seeks-project.info", "seesaa.jp", "seesources.com",
      "semager.de", "sency.com", "sengine.info", "setooz.com", "seznam.cz", "sgyba.com",
      "sharelook.fr", "shodanhq.com", "sify.com", "silobreaker.com", "similarpages.com", "similarsitesearch.com",
      "similicio.us", "simmani.com", "sitedebusca.com", "siteslikesites.com", "skynet.be", "slidefinder.net",
      "slider.com", "slikk.com", "sm.cn", "sm.de", "smartaddressbar.com", "smartshopping.com",
      "snap.do", "snappyfingers.com", "so.com", "social-searcher.com", "sogou.com", "soku.com",
      "soorsa.com", "soso.com", "spacetime.com", "speedbit.com", "sperse.com", "spezify.com",
      "spokeo.com", "sputnik.ru", "spysee.jp", "squikoo.com", "squishysquashysearch.com", "srpko.com",
      "stagram.com", "start.fyi", "startab.me", "startpagina.nl", "startsiden.no", "startupbin.com",
      "stinkyteddy.com", "stylig.com", "suche.info", "suchen.de", "suchmaschine.com", "suchnase.de",
      "surfcanyon.com", "surfwax.com", "sweetim.com", "sweetsearch.com", "sysoon.com", "talimba.com",
      "talktalk.co.uk", "targ8.com", "tarmot.com", "tattoodle.com", "tdc.dk", "technorati.com",
      "teoma.com", "terra.cl", "terra.com", "terra.com.br", "terra.es", "thenet1.com",
      "thiv.net", "thunderstone.com", "tinker.com", "tiscali.cz", "tiscali.it", "tixuma.de",
      "toile.com", "toolbarhome.com", "toppreise.ch", "topsite.com", "topsy.com", "tor.link",
      "torry.io", "traveltimeplatform.com", "tripat.de", "trooker.com", "trouvez.com", "trovando.it",
      "trovarapido.com", "trusted-search.com", "turboscout.com", "twicsy.com", "twingine.com", "twingly.com",
      "twipho.net", "twithority.com", "unbubble.eu", "uol.com.br", "url.org", "username.ro",
      "v9.com", "vadlo.com", "vatrouver.com", "vebidoo.de", "vector.us", "verbase.com",
      "veryicon.com", "vi-view.com", "vigoos.com", "vinden.nl", "vindex.nl", "virgilio.it",
      "virtuallrc.com", "visto.gr", "visvo.com", "voila.fr", "volny.cz", "volunia.com",
      "vs-maschinenbau.de", "walhello.com", "walhello.de", "walhello.info", "walhello.nl", "walla.co.il",
      "wbsrch.com", "web.nl", "webc-i.com", "webcrawler.com", "webfetch.com", "webnocular.com",
      "weborama.fr", "websearch.com", "webssearches.com", "webwombat.com.au", "wedoo.com", "wiki.com",
      "wink.com", "witch.de", "woopie.jp", "wotbox.com", "wow.com", "wp.pl",
      "wyw.hu", "x-recherche.com", "xaarky.es", "xayn.com", "yabado.de", "yabigo.com",
      "yam.com", "yamli.com", "yasni.at", "yasni.ch", "yasni.co.uk", "yasni.com",
      "yasni.de", "yatedo.com", "yatedo.fr", "yellowmap.de", "yep.com", "yippy.com",
      "yometa.com", "yottos.ru", "you.com", "youdao.com", "yougoo.fr", "zanran.com",
      "zapmeta.com", "zeekly.com", "zeppy.io", "zhongsou.com", "zoek.nl", "zoeken.nl",
      "zoohoo.cz", "zoominfo.com", "zoznam.sk", "zum.com", "zuula.com", "zxuso.com"
  };

  private static Set<String> sAllAlternativeRootsSet;

  private static synchronized Set<String> getAlternativeRootsSet() {
    if (sAllAlternativeRootsSet == null) {
      Set<String> set = new HashSet<>(Arrays.asList(HIGH_PRIORITY_ALTERNATIVE_DOMAINS));
      set.addAll(Arrays.asList(ALTERNATIVE_ROOT_DOMAINS));
      sAllAlternativeRootsSet = set;
    }
    return sAllAlternativeRootsSet;
  }

  static int getSearchEngineMode(SharedPreferences prefs) {
    return prefs != null ? prefs.getInt(KEY_SEARCH_ENGINE_MODE, MODE_UNRESTRICTED) : MODE_UNRESTRICTED;
  }

  public static int getSearchEngineMode(Context context) {
    return getSearchEngineMode(SelfControlManager.getPrefs(context));
  }

  public static void setSearchEngineModeDirect(Context context, int mode) {
    SelfControlManager.getPrefs(context).edit().putInt(KEY_SEARCH_ENGINE_MODE, mode).apply();
    SelfControlManager.removePendingChange(context, SelfControlManager.ACTION_TYPE_SET_SEARCH_ENGINE_MODE);
    SelfControlManager.applyBrowserAndWebViewPolicies(context);
  }

  static Set<String> getAllowedMajorEngineIds(SharedPreferences prefs) {
    Set<String> saved = prefs != null ? prefs.getStringSet(KEY_ALLOWED_MAJOR_ENGINES, null) : null;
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

  public static Set<String> getAllowedMajorEngineIds(Context context) {
    return getAllowedMajorEngineIds(SelfControlManager.getPrefs(context));
  }

  public static void setAllowedMajorEngineIdsDirect(Context context, Set<String> ids) {
    Set<String> safeIds = ids != null ? new HashSet<>(ids) : Collections.emptySet();
    SelfControlManager.getPrefs(context).edit().putStringSet(KEY_ALLOWED_MAJOR_ENGINES, safeIds).apply();
    SelfControlManager.removePendingChange(context, SelfControlManager.ACTION_TYPE_SET_ALLOWED_SEARCH_ENGINES);
    SelfControlManager.applyBrowserAndWebViewPolicies(context);
  }

  /**
   * Returns the primary allowed MajorEngine (prioritizing Google -> DuckDuckGo -> Bing -> first allowed)
   * for locking Chromium's DefaultSearchProvider when in Strict Allowlist mode, or {@code null}
   * if no major engine is allowed.
   */
  static MajorEngine getPrimaryAllowedEngine(SharedPreferences prefs) {
    Set<String> allowedIds = getAllowedMajorEngineIds(prefs);
    if (allowedIds.isEmpty()) {
      return null;
    }
    for (MajorEngine engine : MAJOR_ENGINES) {
      if (allowedIds.contains(engine.id)) {
        return engine;
      }
    }
    return null;
  }

  public static MajorEngine getPrimaryAllowedEngine(Context context) {
    return getPrimaryAllowedEngine(SelfControlManager.getPrefs(context));
  }

  /**
   * Returns all search engine domains that must be blocked under the current active policy,
   * ordered by priority (unapproved major engines -> active modern alternatives -> legacy catalog).
   */
  static List<String> getBlockedDomainsForPolicy(SharedPreferences prefs) {
    int mode = getSearchEngineMode(prefs);
    boolean safeSearchForced = SelfControlManager.isBrowserSafeSearchForced(prefs);
    if (mode == MODE_UNRESTRICTED && !safeSearchForced) {
      return Collections.emptyList();
    }

    Set<String> blocked = new LinkedHashSet<>();
    Set<String> allowedIds = getAllowedMajorEngineIds(prefs);

    // 1. If Strict Allowlist mode, block any major engines that are NOT allowed (plus www. variants)
    if (mode == MODE_STRICT_ALLOWLIST) {
      for (MajorEngine engine : MAJOR_ENGINES) {
        if (!allowedIds.contains(engine.id)) {
          for (String d : engine.domains) {
            String clean = d.trim();
            if (!clean.isEmpty()) {
              blocked.add(clean);
              if (!clean.startsWith("www.") && !clean.startsWith("search.") && !clean.startsWith("m.")) {
                blocked.add("www." + clean);
              }
            }
          }
        }
      }
    } else if (safeSearchForced) {
      // When Force SafeSearch is ON (even in Block Alternatives or Unrestricted mode), block major engines
      // that lack strict SafeSearch enforcement (e.g. Yandex, Baidu, SearX, Yahoo) unless explicitly in Strict Allowlist
      for (MajorEngine engine : MAJOR_ENGINES) {
        if (!engine.supportsSafeSearch) {
          for (String d : engine.domains) {
            String clean = d.trim();
            if (!clean.isEmpty()) {
              blocked.add(clean);
              if (!clean.startsWith("www.") && !clean.startsWith("search.") && !clean.startsWith("m.")) {
                blocked.add("www." + clean);
              }
            }
          }
        }
      }
    }

    // 2. In MODE_BLOCK_ALTERNATIVES, MODE_STRICT_ALLOWLIST, or when SafeSearch is forced,
    // block high-priority modern alternative engines first, then the full legacy catalog.
    if (mode != MODE_UNRESTRICTED || safeSearchForced) {
      blocked.addAll(Arrays.asList(HIGH_PRIORITY_ALTERNATIVE_DOMAINS));
      blocked.addAll(Arrays.asList(ALTERNATIVE_ROOT_DOMAINS));
    }

    return new ArrayList<>(blocked);
  }

  public static List<String> getBlockedDomainsForPolicy(Context context) {
    return getBlockedDomainsForPolicy(SelfControlManager.getPrefs(context));
  }

  /**
   * Returns lowercase search engine brand names/titles that are currently blocked in Browser Settings
   * (e.g. Chrome Settings -> Search engine picker) when Strict Allowlist or SafeSearch is active.
   */
  public static List<String> getBlockedEnginePickerNames(Context context) {
    int mode = getSearchEngineMode(context);
    boolean safeSearchForced = SelfControlManager.isBrowserSafeSearchForced(context);
    if (mode == MODE_UNRESTRICTED && !safeSearchForced) {
      return Collections.emptyList();
    }
    Set<String> allowedIds = getAllowedMajorEngineIds(context);
    List<String> names = new ArrayList<>();
    for (MajorEngine engine : MAJOR_ENGINES) {
      boolean isBlocked =
          (mode == MODE_STRICT_ALLOWLIST && !allowedIds.contains(engine.id))
              || (mode != MODE_STRICT_ALLOWLIST && safeSearchForced && !engine.supportsSafeSearch);
      if (isBlocked) {
        names.add(engine.displayName.toLowerCase(Locale.ROOT));
        names.add(engine.id.toLowerCase(Locale.ROOT));
        if ("bing".equals(engine.id)) {
          names.add("microsoft bing");
        } else if ("yahoo".equals(engine.id)) {
          names.add("yahoo!");
          names.add("yahoo! japan");
        } else if ("brave".equals(engine.id)) {
          names.add("brave search");
        } else if ("searx".equals(engine.id)) {
          names.add("searxng");
        }
      }
    }
    return names;
  }

  /**
   * Fast, multi-token check for on-screen URL, address bar, breadcrumb, or domain blocking in accessibility service.
   * Extracts and checks every domain-like token inside {@code text}, even if surrounded by titles, spaces, or query parameters.
   */
  public static boolean isSearchEngineDomainBlocked(Context context, String text) {
    return findBlockedSearchEngineDomainInText(context, text) != null;
  }

  public static String findBlockedSearchEngineDomainInText(Context context, String text) {
    return findBlockedSearchEngineDomainInText(SelfControlManager.getPrefs(context), text);
  }

  static String findBlockedSearchEngineDomainInText(SharedPreferences prefs, String text) {
    if (text == null || text.isEmpty()) {
      return null;
    }
    int mode = getSearchEngineMode(prefs);
    boolean safeSearchForced = SelfControlManager.isBrowserSafeSearchForced(prefs);
    if (mode == MODE_UNRESTRICTED && !safeSearchForced) {
      return null;
    }

    String lower = text.trim().toLowerCase(Locale.ROOT);
    if (!lower.contains(".")) {
      return null;
    }

    Set<String> allowedIds = mode == MODE_STRICT_ALLOWLIST ? getAllowedMajorEngineIds(prefs) : null;
    Set<String> altRoots = getAlternativeRootsSet();

    // Split on whitespace and common URL/breadcrumb/title delimiters while keeping dots and hyphens
    String[] tokens = lower.split("[\\s›|—–\\(\\)\"'<>\\[\\],;]+");
    for (String rawToken : tokens) {
      if (rawToken.indexOf('.') <= 0) {
        continue;
      }
      String cleanHost = rawToken;
      if (cleanHost.startsWith("http://")) {
        cleanHost = cleanHost.substring(7);
      } else if (cleanHost.startsWith("https://")) {
        cleanHost = cleanHost.substring(8);
      }
      // Strip path, query string, fragment, or port
      int cutIdx = cleanHost.length();
      for (int i = 0; i < cleanHost.length(); i++) {
        char c = cleanHost.charAt(i);
        if (c == '/' || c == '?' || c == '#' || c == ':' || c == '&') {
          cutIdx = i;
          break;
        }
      }
      if (cutIdx < cleanHost.length()) {
        cleanHost = cleanHost.substring(0, cutIdx);
      }
      // Trim leading/trailing dots
      while (cleanHost.startsWith(".")) {
        cleanHost = cleanHost.substring(1);
      }
      while (cleanHost.endsWith(".")) {
        cleanHost = cleanHost.substring(0, cleanHost.length() - 1);
      }
      if (cleanHost.indexOf('.') <= 0 || cleanHost.length() < 4) {
        continue;
      }

      // 1. Check Major Engines
      for (MajorEngine engine : MAJOR_ENGINES) {
        for (String d : engine.domains) {
          String dom = d.trim();
          if (cleanHost.equals(dom) || cleanHost.endsWith("." + dom)) {
            if (mode == MODE_STRICT_ALLOWLIST) {
              if (!allowedIds.contains(engine.id)) {
                return cleanHost;
              }
            } else if (safeSearchForced && !engine.supportsSafeSearch) {
              return cleanHost;
            }
            break;
          }
        }
      }

      // 2. Check Alternative Roots (O(labels) suffix lookup)
      if (altRoots.contains(cleanHost)) {
        return cleanHost;
      }
      int pos = 0;
      while (true) {
        int idx = cleanHost.indexOf('.', pos);
        if (idx < 0 || idx + 1 >= cleanHost.length()) {
          break;
        }
        String suffix = cleanHost.substring(idx + 1);
        if (altRoots.contains(suffix)) {
          return cleanHost;
        }
        pos = idx + 1;
      }
    }

    return null;
  }

  public static String getModeSummary(Context context) {
    boolean safeSearch = SelfControlManager.isBrowserSafeSearchForced(context);
    int mode = getSearchEngineMode(context);
    String safeSearchBadge =
        safeSearch ? "🛡️ SafeSearch: FORCED ON" : "⚪ SafeSearch: Off";
    String modeDesc;
    switch (mode) {
      case MODE_BLOCK_ALTERNATIVES:
        modeDesc = "750+ Alternative/Unfiltered Engines Blocked";
        break;
      case MODE_STRICT_ALLOWLIST:
        int allowedCount = getAllowedMajorEngineIds(context).size();
        MajorEngine primary = getPrimaryAllowedEngine(context);
        modeDesc =
            primary != null
                ? "Strict Allowlist ("
                    + allowedCount
                    + " allowed • Default: "
                    + primary.displayName
                    + ")"
                : "Strict Allowlist (0 allowed • All Major Engines Blocked)";
        break;
      case MODE_UNRESTRICTED:
      default:
        modeDesc =
            safeSearch
                ? "Unfiltered Engines Auto-Blocked (Yandex/Baidu/SearX + 750+ Alt)"
                : "All Web Search Engines Accessible";
        break;
    }
    return safeSearchBadge + " • " + modeDesc;
  }
}
